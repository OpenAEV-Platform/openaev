package io.openaev.service.queue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.*;
import io.openaev.config.QueueConfig;
import io.openaev.driver.RabbitmqDriver;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

@Slf4j
public class BatchQueueService<T extends Queueable> {
  private final RabbitmqDriver rabbitmqDriver;

  private final Class<T> clazz;

  /**
   * The setter allows changing the queueExecution once the queue service has been created. It can
   * be used to avoid circular dependencies problems
   */
  @Setter private QueueExecution<T> queueExecution;

  public static final String ROUTING_KEY = "_push_routing_%s";
  public static final String EXCHANGE_KEY = "_amqp.%s.exchange";
  public static final String QUEUE_NAME = "_execution_%s";

  protected ObjectMapper mapper;

  private Connection connection;
  private final List<Channel> publisherChannels = new CopyOnWriteArrayList<>();
  private final String routingKey;
  private final String exchangeName;
  private final String queueName;

  // ConcurrentHashMap: read/mutated from both the AMQP delivery threads (deliverCallback, on a new
  // key) and the dedicated scheduler thread (the periodic flush below) with no external locking. A
  // plain HashMap under that access pattern can throw ConcurrentModificationException inside the
  // scheduler's task — which, being uncaught in a scheduleAtFixedRate Runnable, silently cancels
  // every future tick for this instance, permanently stalling the queue with no error logged.
  private final Map<Integer, BlockingQueue<T>> queue;

  // One entry per RabbitMQ delivery, keyed by instance rather than equals(): a re-published copy
  // of an element (same id) arrives as a separate delivery, and must not overwrite the delivery
  // tag of the original, which would then never be acknowledged. Synchronized wrapper because the
  // AMQP delivery threads and the batch workers write to it concurrently.
  private final Map<T, DeliveryContext> deliveryTable =
      Collections.synchronizedMap(new IdentityHashMap<>());

  private final QueueConfig queueConfig;
  private final ScheduledExecutorService reconnectionExecutor;
  // Several signals report the same failure (deleting a queue cancels each of its consumers): only
  // the first schedules a reconnection, otherwise each extra attempt closes the healthy connection
  // rebuilt by the previous one, losing its in-flight acks
  private final AtomicBoolean reconnectionScheduled = new AtomicBoolean(false);
  private volatile boolean stopped;
  private final ScheduledExecutorService scheduledExecutor;
  private final ShutdownListener shutdownListener;

  private final List<Channel> consumerChannels = new CopyOnWriteArrayList<>();
  // ConcurrentHashMap for the same reason as `queue` above: computeIfAbsent on a plain HashMap is
  // not atomic for concurrent callers on a new key, so the AMQP delivery thread's immediate-trigger
  // path (deliverCallback -> processBufferedBatch) racing the scheduler's periodic call for the
  // same brand-new workerId can hand two different callers two different AtomicBoolean instances
  // for what should be one shared guard — desyncing it permanently stuck at true for that worker,
  // with no exception thrown (compareAndSet just silently keeps returning false).
  private final Map<Integer, AtomicBoolean> insertInProgress = new ConcurrentHashMap<>();
  private final ExecutorService executor;

  /**
   * Public constructor of the BatchQueueService
   *
   * @param clazz the class of element that will be processed
   * @param queueExecution the method to handle a list of the class element
   * @param rabbitmqPrefix the rabbitmq prefix (used for queue naming)
   * @param mapper the mapper to use
   * @param queueConfig the queue config to use
   * @param rabbitmqDriver the driver used to create a dedicated ConnectionFactory per instance
   * @throws IOException In case of issue when communicating with rabbitMQ
   * @throws TimeoutException In case of a non responding rabbitMQ
   */
  public BatchQueueService(
      Class<T> clazz,
      QueueExecution<T> queueExecution,
      String rabbitmqPrefix,
      ObjectMapper mapper,
      QueueConfig queueConfig,
      RabbitmqDriver rabbitmqDriver)
      throws IOException, TimeoutException {
    this.clazz = clazz;
    this.queueExecution = queueExecution;
    this.mapper = mapper;
    this.queueConfig = queueConfig;
    this.rabbitmqDriver = rabbitmqDriver;

    executor = Executors.newFixedThreadPool(queueConfig.getWorkerNumber());
    shutdownListener = this::handleConnectionShutdown;
    exchangeName =
        rabbitmqPrefix + String.format(BatchQueueService.EXCHANGE_KEY, queueConfig.getQueueName());
    routingKey =
        rabbitmqPrefix + String.format(BatchQueueService.ROUTING_KEY, queueConfig.getQueueName());
    queueName =
        rabbitmqPrefix + String.format(BatchQueueService.QUEUE_NAME, queueConfig.getQueueName());

    // The queue that will contain the object we need to process
    queue = new ConcurrentHashMap<>();
    for (int i = 0; i < queueConfig.getWorkerNumber(); i++) {
      queue.put(i, new LinkedBlockingQueue<>());
    }

    // Nothing stops an instance whose constructor failed: an open connection would keep its
    // non-daemon threads alive
    try {
      establishConnection();
    } catch (IOException | TimeoutException | RuntimeException failure) {
      abortConnection();
      executor.shutdownNow();
      throw failure;
    }

    // A scheduler to handle batches that did not reach the critical mass. Wrapped in a try/catch as
    // a second, independent safeguard: an uncaught exception here would otherwise cancel every
    // future invocation of this scheduleAtFixedRate task permanently (a standalone JDK footgun,
    // unrelated to the map's thread-safety above), silently stalling the queue with nothing logged.
    this.scheduledExecutor = Executors.newSingleThreadScheduledExecutor();
    this.scheduledExecutor.scheduleAtFixedRate(
        () -> {
          try {
            queue.keySet().forEach(this::processBufferedBatch);
          } catch (Exception e) {
            log.error("Error while flushing buffered batches for queue {}", queueName, e);
          }
        },
        this.queueConfig.getWorkerFrequency(),
        this.queueConfig.getWorkerFrequency(),
        TimeUnit.MILLISECONDS);

    // Reconnection executor that we will start if we ever lose connection
    this.reconnectionExecutor = Executors.newScheduledThreadPool(1);
  }

  /**
   * Method to establish connection with rabbitMQ
   *
   * @throws IOException in case of issue while connecting to the server
   * @throws TimeoutException in case of issue while connecting to the server
   */
  private void establishConnection() throws IOException, TimeoutException {
    ConnectionFactory factory = rabbitmqDriver.createBatchConnectionFactory();
    connection = factory.newConnection();

    // Handle shutdown
    connection.addShutdownListener(shutdownListener);

    // Create consumers that will handle the processing
    createChannels();
  }

  /**
   * Creates a consumer for the queue
   *
   * @throws IOException In case of issue when communicating with rabbitMQ
   */
  private void createChannels() throws IOException {
    try {
      for (int i = 0; i < queueConfig.getPublisherNumber(); ++i) {
        // Creation of the channels, exchange and queue
        Channel publisherChannel = connection.createChannel();
        publisherChannel.basicQos(queueConfig.getPublisherQos()); // Per publisher limit
        publisherChannel.exchangeDeclare(exchangeName, "topic", true);
        Map<String, Object> arguments = new HashMap<>();
        arguments.put("x-queue-type", "quorum");
        publisherChannel.queueDeclare(queueName, true, false, false, arguments);
        publisherChannel.queueBind(queueName, exchangeName, routingKey);
        publisherChannels.add(publisherChannel);
      }

      consumerChannels.clear();

      for (int i = 0; i < queueConfig.getConsumerNumber(); ++i) {
        Channel consumerChannel = connection.createChannel();
        consumerChannels.add(consumerChannel);
        consumerChannel.basicQos(queueConfig.getConsumerQos());

        // What to do when a message is consumed
        DeliverCallback deliverCallback =
            (consumerTag, delivery) -> {
              // We get the object to process
              String message = new String(delivery.getBody(), StandardCharsets.UTF_8);
              log.trace("Received message from queue {} : '{}'", queueName, message);

              // Unmarshalling of our object and setting it in the queue for processing
              T element = mapper.readValue(message, clazz);
              int elementKey = groupByKey(element);
              queue
                  .computeIfAbsent(elementKey, integer -> new LinkedBlockingQueue<>())
                  .add(element);

              // Add the message and delivery tag into a hashmap that will allow us to ack when
              // we've inserted in base
              deliveryTable.put(
                  element,
                  DeliveryContext.builder()
                      .tag(delivery.getEnvelope().getDeliveryTag())
                      .deliveryChannel(consumerChannel)
                      .build());

              // If we reach a critical mass, we take care of it immediately
              if (queue.get(elementKey).size() > this.queueConfig.getMaxSize()) {
                processBufferedBatch(elementKey);
              }
            };

        // RabbitMQ can cancel the consumer while keeping the channel open (e.g. the quorum queue
        // consumer timeout on RabbitMQ 4.3+): without a new subscription the queue is never read
        // again, so reconnect
        CancelCallback cancelCallback =
            consumerTag -> {
              log.error(
                  "Consumer {} on queue {} was cancelled by the broker, reconnecting",
                  consumerTag,
                  queueName);
              scheduleReconnection();
            };

        // A broker-side channel close (e.g. the delivery acknowledgement timeout on RabbitMQ
        // before 4.3) leaves the connection open, so the connection listener never fires
        consumerChannel.addShutdownListener(this::handleConsumerChannelShutdown);

        // Setting up the consumer itself
        consumerChannel.basicConsume(
            queueName,
            false,
            String.format("consumer-%s-%d", queueConfig.getQueueName(), i),
            false,
            false,
            null,
            deliverCallback,
            cancelCallback);
      }
    } catch (IOException e) {
      log.error("Error creating consumer: {}", e.getMessage(), e);
      throw e;
    }
  }

  /**
   * Handle the connection shutdown
   *
   * @param cause the cause of the shutdown
   */
  private void handleConnectionShutdown(ShutdownSignalException cause) {
    // If we're just closing openaev, all is good
    if (cause.isInitiatedByApplication()) {
      log.info("Connection shut down by application");
      return;
    }

    // Otherwise, we lost the connection to the server
    log.error("Connection lost unexpectedly: {}", cause.getMessage(), cause);
    connection.removeShutdownListener(shutdownListener);

    // Start trying to reconnect
    scheduleReconnection();
  }

  /**
   * Handle the shutdown of a consumer channel
   *
   * @param cause the cause of the shutdown
   */
  private void handleConsumerChannelShutdown(ShutdownSignalException cause) {
    // Closed by us (stop, reconnection) or by a connection loss, which is handled on its own
    if (cause.isInitiatedByApplication() || cause.isHardError()) {
      return;
    }
    log.error(
        "Consumer channel of queue {} closed by the broker: {}", queueName, cause.getMessage());
    scheduleReconnection();
  }

  /** Schedule a reconnection, unless one is already pending or the service is stopping */
  private void scheduleReconnection() {
    if (reconnectionExecutor == null
        || reconnectionExecutor.isShutdown()
        || !reconnectionScheduled.compareAndSet(false, true)) {
      return;
    }
    reconnectionExecutor.schedule(this::attemptReconnection, 10, TimeUnit.SECONDS);
  }

  /** Reconnection attempt */
  private void attemptReconnection() {
    log.info("Attempting RabbitMQ reconnection");

    // Released before the new connection exists, so a failure of the new connection still gets
    // its own reconnection. Closing the old resources below cannot re-schedule one: those signals
    // are initiated by the application and ignored
    reconnectionScheduled.set(false);

    try {
      // Close the resources
      closeResources();

      // Deliveries buffered from the closed channels can no longer be acked: RabbitMQ requeues
      // them and delivers them again on the new channels, so drop them to avoid a double run
      queue.values().forEach(BlockingQueue::clear);
      deliveryTable.clear();

      // Trying to reestablish connection
      establishConnection();

      // stop() can run while the connection is being opened: it then closed the old one only
      if (stopped) {
        closeResources();
        return;
      }

      log.info("Reconnection successful");

    } catch (Exception e) {
      log.error(String.format("Reconnection attempt failed: %s", e.getMessage()), e);

      // We failed. We schedule a new try, unless a signal of the new connection already did
      scheduleReconnection();
    }
  }

  /** Close the resources */
  private void closeResources() throws IOException, TimeoutException {
    try {
      // Close consumer channels
      for (Channel channel : consumerChannels) {
        if (channel != null && channel.isOpen()) {
          channel.close();
        }
      }

      // Closing the publishing channel
      for (Channel channel : publisherChannels) {
        if (channel != null && channel.isOpen()) {
          channel.close();
        }
      }

      // Close the connection if it's open
      if (connection != null && connection.isOpen()) {
        connection.close();
      }
    } catch (Exception e) {
      log.warn("Error closing resources: {}", e.getMessage());
      throw e;
    } finally {
      publisherChannels.clear();
      consumerChannels.clear();
      // Still open when closing a channel failed
      abortConnection();
    }
  }

  /** Closes the connection without waiting for the broker and without throwing */
  private void abortConnection() {
    if (connection != null && connection.isOpen()) {
      connection.abort();
    }
  }

  /** Purge all messages from the queue and reset internal state. */
  public void purge() throws IOException {
    // 1. Purge the RabbitMQ server queue (removes messages not yet delivered to consumers)
    if (!publisherChannels.isEmpty()) {
      Channel channel = publisherChannels.getFirst();
      if (channel != null && channel.isOpen()) {
        channel.queuePurge(queueName);
      }
    }

    // 2. Clear the internal buffer (messages consumed but not yet batched)
    queue.values().forEach(BlockingQueue::clear);

    // 3. Wait for any in-flight batch to finish so it can ack/reject its own messages
    for (AtomicBoolean inProgress : insertInProgress.values()) {
      while (inProgress.get()) {
        try {
          Thread.sleep(50);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
          break;
        }
      }
    }

    // 4. Reject any remaining unacknowledged messages (consumed from RabbitMQ but never batched)
    //    to free the consumer's prefetch (QOS) slots
    synchronized (deliveryTable) {
      for (DeliveryContext context : deliveryTable.values()) {
        try {
          if (context.getDeliveryChannel().isOpen()) {
            context.rejectWithoutRequeue();
          }
        } catch (Exception e) {
          log.warn("Failed to reject message during purge: {}", e.getMessage());
        }
      }
      deliveryTable.clear();
    }
    insertInProgress.values().forEach(a -> a.set(false));
  }

  @PreDestroy
  public void stop() throws IOException, TimeoutException {
    stopped = true;
    scheduledExecutor.shutdownNow();
    executor.shutdownNow();
    reconnectionExecutor.shutdownNow();
    closeResources();
  }

  /**
   * Process messages in the queue buffer. It will only process as many messages as what's
   * configures in openbas.queue-config.<name of the queue>.max-size
   */
  public void processBufferedBatch(int workerId) {
    if (insertInProgress
        .computeIfAbsent(workerId, integer -> new AtomicBoolean(false))
        .compareAndSet(false, true)) {
      executor.execute(
          () -> {
            // Released in a finally: an exception escaping the loop would otherwise leave this
            // worker marked as busy forever, and its buffered messages would never be processed
            try {
              do {
                // Draining the queue into the list with a max size
                List<T> currentBatch = new ArrayList<>();
                queue.get(workerId).drainTo(currentBatch);

                // If the list is not empty, we process it
                List<T> processedElement = new ArrayList<>();
                if (!currentBatch.isEmpty()) {
                  if (queueExecution == null) {
                    log.warn(
                        "Batch of {} elements skipped: queueExecution not set yet",
                        currentBatch.size());
                  } else {
                    log.info("Processing batch of {}", currentBatch.size());
                    try {
                      processedElement.addAll(queueExecution.perform(currentBatch));
                    } catch (Exception e) {
                      log.error("Error processing batch - Error during ingestion", e);
                    }
                  }
                }

                // Every delivery of the batch is either acked (processed) or rejected (not
                // processed), matched by instance: two equal elements are two deliveries
                Set<T> processed = Collections.newSetFromMap(new IdentityHashMap<>());
                processed.addAll(processedElement);
                for (T element : currentBatch) {
                  // Null when a purge or a reconnection already dropped the delivery
                  DeliveryContext context = deliveryTable.remove(element);
                  if (context == null) {
                    continue;
                  }
                  boolean ack = processed.contains(element);
                  try {
                    if (ack) {
                      context.ack();
                    } else {
                      // To avoid having elements that are not properly processed but can never
                      // be, we're not requeueing them.
                      context.rejectWithoutRequeue();
                    }
                  } catch (IOException | ShutdownSignalException e) {
                    log.error(
                        String.format(
                            "Error processing batch - Cannot %s the message: %s",
                            ack ? "Ack" : "Nack", e.getMessage()),
                        e);
                  }
                }
              } while (queue.get(workerId).size() > (queueConfig.getMaxSize() * 0.75));
            } finally {
              insertInProgress.get(workerId).set(false);
            }
          });
    }
  }

  /**
   * Publish a stringified object of type T into the queue
   *
   * @param element the T object to publish
   * @throws IOException in case of error during the publish
   */
  public void publish(T element) throws IOException {
    try {
      publisherChannels
          .get(element.hashCode() % publisherChannels.size())
          .basicPublish(
              exchangeName, routingKey, null, mapper.writeValueAsString(element).getBytes());
    } catch (IOException e) {
      log.error(String.format("Error publishing batch: %s", e.getMessage()), e);
      throw e;
    } catch (RuntimeException e) {
      log.error(
          String.format("Error publishing batch, unhandled exception: %s", e.getMessage()), e);
      throw e;
    }
  }

  /**
   * Purge a queue
   *
   * @throws IOException in case of error during the publish
   */
  public void forcePurge() throws IOException {
    try {
      publisherChannels.getFirst().queuePurge(queueName);
    } catch (IOException e) {
      log.error(String.format("Error publishing batch: %s", e.getMessage()), e);
      throw e;
    }
  }

  /**
   * Get the id of the worker depending on the key of the element and the number of workers
   *
   * @param element the element that we need to process
   * @return the id of the worker
   */
  private int groupByKey(T element) {
    if (element.getUniqueElementKey() != null && !element.getUniqueElementKey().isEmpty()) {
      return element.getUniqueElementKey().hashCode() % queueConfig.getWorkerNumber();
    }
    return 0;
  }
}
