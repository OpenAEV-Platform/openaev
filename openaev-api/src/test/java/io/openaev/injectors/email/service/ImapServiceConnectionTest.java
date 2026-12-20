package io.openaev.injectors.email.service;

import static io.openaev.database.model.SettingKeys.IMAP_SERVICE_ERROR;
import static io.openaev.utils.base.ExternalServiceFailure.AUTHENTICATION_REFUSED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Setting;
import io.openaev.database.repository.CommunicationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.SettingRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.FileService;
import io.openaev.utils.base.ExternalServiceBase;
import jakarta.mail.AuthenticationFailedException;
import jakarta.mail.Folder;
import jakarta.mail.MessagingException;
import jakarta.mail.Store;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * The IMAP connection must never run at bean creation: an unreachable server would hold the API
 * startup for the OS TCP timeout. The store is only created there, and the scheduled listener
 * connects it.
 */
@ExtendWith(MockitoExtension.class)
class ImapServiceConnectionTest {

  private static final String HOST = "imap.openaev.test";
  private static final int PORT = 993;
  private static final String USERNAME = "mailbox@openaev.test";
  private static final String PASSWORD = "secret";
  private static final String SENT_FOLDER = "Sent";
  private static final String INBOX_FOLDER = "INBOX";

  @Mock private UserRepository userRepository;
  @Mock private InjectRepository injectRepository;
  @Mock private CommunicationRepository communicationRepository;
  @Mock private FileService fileService;
  @Mock private Environment env;
  @Mock private SettingRepository settingRepository;
  @Mock private TenantScopedTransaction tenantScopedTransaction;

  private ImapService imapService;

  @BeforeEach
  void beforeEach() {
    imapService =
        new ImapService(
            userRepository,
            injectRepository,
            communicationRepository,
            fileService,
            env,
            settingRepository,
            tenantScopedTransaction);
    ReflectionTestUtils.setField(imapService, "enabled", true);
    ReflectionTestUtils.setField(imapService, "host", HOST);
    ReflectionTestUtils.setField(imapService, "port", PORT);
    ReflectionTestUtils.setField(imapService, "username", USERNAME);
    ReflectionTestUtils.setField(imapService, "password", PASSWORD);
    ReflectionTestUtils.setField(imapService, "sentFolder", SENT_FOLDER);
    ReflectionTestUtils.setField(imapService, "inboxFolders", List.of(INBOX_FOLDER));

    // Pass-through, so the platform writes of the service state and the inbox cursor run
    lenient()
        .when(tenantScopedTransaction.executeAsPlatformWrite(any(TxCtx.class), any(Supplier.class)))
        .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(1).get());
    lenient()
        .doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(1).run();
              return null;
            })
        .when(tenantScopedTransaction)
        .executeAsPlatformWrite(any(TxCtx.class), any(Runnable.class));
    lenient()
        .when(settingRepository.findByKeyAndTenantIsNull(anyString()))
        .thenAnswer(invocation -> Optional.of(new Setting(invocation.getArgument(0), "0")));
  }

  private void givenImapEnvironment() {
    when(env.getProperty("openaev.mail.imap.ssl.enable")).thenReturn("true");
    when(env.getProperty("openaev.mail.imap.ssl.trust")).thenReturn("*");
    when(env.getProperty("openaev.mail.imap.auth")).thenReturn("true");
    when(env.getProperty("openaev.mail.imap.starttls.enable")).thenReturn("false");
  }

  private void init() {
    ReflectionTestUtils.invokeMethod(imapService, "init");
  }

  private Store givenStore() {
    Store store = mock(Store.class);
    ReflectionTestUtils.setField(imapService, "imapStore", store);
    return store;
  }

  /** An empty folder: the sync opens it, reads a count of zero and parses nothing. */
  private Folder emptyFolder(String name) throws MessagingException {
    Folder folder = mock(Folder.class);
    lenient().when(folder.getName()).thenReturn(name);
    lenient().when(folder.getMessageCount()).thenReturn(0);
    return folder;
  }

  private void assertServiceStateSaved(boolean expected) {
    assertThat(imapService.isServiceAvailable()).isEqualTo(expected);
    verify(settingRepository)
        .save(
            argThat(
                setting ->
                    "imap_service_available".equals(setting.getKey())
                        && String.valueOf(expected).equals(setting.getValue())));
  }

  private List<String> savedErrors() {
    ArgumentCaptor<Setting> saved = ArgumentCaptor.forClass(Setting.class);
    verify(settingRepository, atLeastOnce()).save(saved.capture());
    return saved.getAllValues().stream()
        .filter(setting -> IMAP_SERVICE_ERROR.key().equals(setting.getKey()))
        .map(Setting::getValue)
        .toList();
  }

  @Nested
  @DisplayName("Startup")
  class Startup {

    @Test
    @Timeout(value = 10, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    @DisplayName("given_imapServerNeverAnswers_should_createStoreWithoutConnecting")
    void given_imapServerNeverAnswers_should_createStoreWithoutConnecting() throws Exception {
      // Arrange: a server that accepts TCP connections but never sends the IMAP greeting
      try (ServerSocket silentServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
        ReflectionTestUtils.setField(imapService, "host", "127.0.0.1");
        ReflectionTestUtils.setField(imapService, "port", silentServer.getLocalPort());
        givenImapEnvironment();

        // Act
        init();

        // Assert
        Store store = (Store) ReflectionTestUtils.getField(imapService, "imapStore");
        assertThat(store).isNotNull();
        assertThat(store.isConnected()).isFalse();
        assertServiceStateSaved(false);
        silentServer.setSoTimeout(200);
        assertThatThrownBy(silentServer::accept).isInstanceOf(SocketTimeoutException.class);
      }
    }

    @Test
    @DisplayName("given_imapDisabled_should_stillCreateStoreAndReportUnavailable")
    void given_imapDisabled_should_stillCreateStoreAndReportUnavailable() {
      // Arrange
      ReflectionTestUtils.setField(imapService, "enabled", false);
      givenImapEnvironment();

      // Act
      init();

      // Assert
      assertThat(ReflectionTestUtils.getField(imapService, "imapStore")).isNotNull();
      assertServiceStateSaved(false);
      assertThat(savedErrors()).containsExactly("");
    }

    @Test
    @DisplayName("given_invalidImapEnvironment_should_notFailStartup")
    void given_invalidImapEnvironment_should_notFailStartup() {
      // Arrange: no IMAP property set, so building the session properties fails

      // Act
      init();

      // Assert
      assertThat(ReflectionTestUtils.getField(imapService, "imapStore")).isNull();
      assertServiceStateSaved(false);
    }
  }

  @Nested
  @DisplayName("Scheduled connection")
  class ScheduledConnection {

    @Test
    @DisplayName("given_disconnectedStore_should_connectReportAvailableAndSync")
    void given_disconnectedStore_should_connectReportAvailableAndSync() throws Exception {
      // Arrange
      Store store = givenStore();
      Folder defaultFolder = mock(Folder.class);
      Folder sentBox = mock(Folder.class);
      Folder sentSync = emptyFolder(SENT_FOLDER);
      Folder inboxSync = emptyFolder(INBOX_FOLDER);
      when(store.isConnected()).thenReturn(false);
      when(store.getDefaultFolder()).thenReturn(defaultFolder);
      when(defaultFolder.getFolder(SENT_FOLDER)).thenReturn(sentBox);
      when(sentBox.exists()).thenReturn(true);
      when(store.getFolder(SENT_FOLDER)).thenReturn(sentSync);
      when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxSync);

      // Act
      imapService.connectionListener();

      // Assert
      verify(store).connect(HOST, PORT, USERNAME, PASSWORD);
      verify(sentBox, never()).create(anyInt());
      assertServiceStateSaved(true);
      verify(sentSync).open(Folder.READ_ONLY);
      verify(inboxSync).open(Folder.READ_ONLY);
    }

    @Test
    @DisplayName("given_missingSentFolder_should_createAndSubscribeIt")
    void given_missingSentFolder_should_createAndSubscribeIt() throws Exception {
      // Arrange
      Store store = givenStore();
      Folder defaultFolder = mock(Folder.class);
      Folder sentBox = mock(Folder.class);
      when(store.isConnected()).thenReturn(false);
      when(store.getDefaultFolder()).thenReturn(defaultFolder);
      when(defaultFolder.getFolder(SENT_FOLDER)).thenReturn(sentBox);
      when(sentBox.exists()).thenReturn(false);
      Folder sentSync = emptyFolder(SENT_FOLDER);
      Folder inboxSync = emptyFolder(INBOX_FOLDER);
      when(store.getFolder(SENT_FOLDER)).thenReturn(sentSync);
      when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxSync);

      // Act
      imapService.connectionListener();

      // Assert
      verify(sentBox).create(Folder.READ_WRITE);
      verify(sentBox).setSubscribed(true);
      assertServiceStateSaved(true);
    }

    @Test
    @DisplayName("given_unreachableServer_should_reportUnavailableAndSkipSync")
    void given_unreachableServer_should_reportUnavailableAndSkipSync() throws Exception {
      // Arrange
      Store store = givenStore();
      when(store.isConnected()).thenReturn(false);
      doThrow(new MessagingException("connect timed out"))
          .when(store)
          .connect(HOST, PORT, USERNAME, PASSWORD);

      // Act
      imapService.connectionListener();

      // Assert
      assertServiceStateSaved(false);
      verify(store, never()).getFolder(anyString());
    }

    @Test
    @DisplayName("given_sentFolderCheckFails_should_closeStoreReportUnavailableAndSkipSync")
    void given_sentFolderCheckFails_should_closeStoreReportUnavailableAndSkipSync()
        throws Exception {
      // Arrange
      Store store = givenStore();
      when(store.isConnected()).thenReturn(false);
      when(store.getDefaultFolder()).thenThrow(new MessagingException("no default folder"));

      // Act
      imapService.connectionListener();

      // Assert
      assertServiceStateSaved(false);
      verify(store).close();
      verify(store, never()).getFolder(anyString());
    }

    @Test
    @DisplayName("given_connectedStore_should_syncWithoutReconnecting")
    void given_connectedStore_should_syncWithoutReconnecting() throws Exception {
      // Arrange
      Store store = givenStore();
      Folder sentSync = emptyFolder(SENT_FOLDER);
      Folder inboxSync = emptyFolder(INBOX_FOLDER);
      when(store.isConnected()).thenReturn(true);
      when(store.getFolder(SENT_FOLDER)).thenReturn(sentSync);
      when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxSync);

      // Act
      imapService.connectionListener();

      // Assert
      verify(store, never()).connect(anyString(), anyInt(), anyString(), anyString());
      verify(sentSync).open(Folder.READ_ONLY);
      verify(inboxSync).open(Folder.READ_ONLY);
    }

    @Test
    @DisplayName("given_imapDisabled_should_neitherConnectNorSync")
    void given_imapDisabled_should_neitherConnectNorSync() throws Exception {
      // Arrange
      ReflectionTestUtils.setField(imapService, "enabled", false);
      Store store = givenStore();

      // Act
      imapService.connectionListener();

      // Assert
      verify(store, never()).isConnected();
      verify(store, never()).connect(anyString(), anyInt(), anyString(), anyString());
      verify(settingRepository, never()).save(any(Setting.class));
    }

    @Test
    @DisplayName("given_storeNotCreatedAtStartup_should_skipWithoutFailing")
    void given_storeNotCreatedAtStartup_should_skipWithoutFailing() throws Exception {
      // Arrange: init failed to create the store

      // Act
      imapService.connectionListener();

      // Assert
      verify(settingRepository, never()).save(any(Setting.class));
    }
  }

  @Nested
  @DisplayName("Failure reason")
  class FailureReason {

    private Logger serviceLogger;
    private ListAppender<ILoggingEvent> logs;
    private Level originalLevel;

    @BeforeEach
    void captureServiceLogs() {
      serviceLogger = (Logger) LoggerFactory.getLogger(ExternalServiceBase.class);
      originalLevel = serviceLogger.getLevel();
      serviceLogger.setLevel(Level.ERROR);
      logs = new ListAppender<>();
      logs.start();
      serviceLogger.addAppender(logs);
    }

    @AfterEach
    void releaseServiceLogs() {
      serviceLogger.detachAppender(logs);
      logs.stop();
      serviceLogger.setLevel(originalLevel);
    }

    private List<ILoggingEvent> errorLogs() {
      return logs.list.stream().filter(event -> event.getLevel() == Level.ERROR).toList();
    }

    @Test
    @DisplayName("given_repeatedFailures_should_saveTheReasonAndLogItOnce")
    void given_repeatedFailures_should_saveTheReasonAndLogItOnce() throws Exception {
      // Arrange
      Store store = givenStore();
      when(store.isConnected()).thenReturn(false);
      doThrow(new AuthenticationFailedException("535 5.7.8 Authentication credentials invalid"))
          .when(store)
          .connect(HOST, PORT, USERNAME, PASSWORD);

      // Act
      imapService.connectionListener();
      imapService.connectionListener();
      imapService.connectionListener();

      // Assert
      assertThat(savedErrors())
          .containsExactly(
              AUTHENTICATION_REFUSED.reason(),
              AUTHENTICATION_REFUSED.reason(),
              AUTHENTICATION_REFUSED.reason());
      assertThat(errorLogs()).hasSize(1);
    }

    @Test
    @DisplayName("given_recoveryThenFailure_should_clearTheReasonAndLogTheNewFailure")
    void given_recoveryThenFailure_should_clearTheReasonAndLogTheNewFailure() throws Exception {
      // Arrange: the login fails, then succeeds, then fails again
      Store store = givenStore();
      Folder defaultFolder = mock(Folder.class);
      Folder sentBox = mock(Folder.class);
      Folder sentSync = emptyFolder(SENT_FOLDER);
      Folder inboxSync = emptyFolder(INBOX_FOLDER);
      when(store.isConnected()).thenReturn(false);
      doThrow(new AuthenticationFailedException("535 5.7.8 Authentication credentials invalid"))
          .doNothing()
          .doThrow(
              new AuthenticationFailedException("535 5.7.8 Authentication credentials invalid"))
          .when(store)
          .connect(HOST, PORT, USERNAME, PASSWORD);
      when(store.getDefaultFolder()).thenReturn(defaultFolder);
      when(defaultFolder.getFolder(SENT_FOLDER)).thenReturn(sentBox);
      when(sentBox.exists()).thenReturn(true);
      when(store.getFolder(SENT_FOLDER)).thenReturn(sentSync);
      when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxSync);

      // Act
      imapService.connectionListener();
      imapService.connectionListener();
      imapService.connectionListener();

      // Assert
      assertThat(savedErrors())
          .containsExactly(AUTHENTICATION_REFUSED.reason(), "", AUTHENTICATION_REFUSED.reason());
      assertThat(errorLogs()).hasSize(2);
    }
  }
}
