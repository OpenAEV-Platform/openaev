package io.openaev.injectors.email.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.context.TenantScopedTransaction;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Communication;
import io.openaev.database.model.Inject;
import io.openaev.database.model.Setting;
import io.openaev.database.model.Tenant;
import io.openaev.database.repository.CommunicationRepository;
import io.openaev.database.repository.InjectRepository;
import io.openaev.database.repository.InjectRepository.InjectTenantRef;
import io.openaev.database.repository.SettingRepository;
import io.openaev.database.repository.UserRepository;
import io.openaev.service.FileService;
import io.openaev.utils.fixtures.CommunicationFixture;
import io.openaev.utils.fixtures.InjectFixture;
import io.openaev.utils.fixtures.UserFixture;
import jakarta.mail.Folder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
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
  private static final String PLAYER = "player@openaev.test";
  private static final String INJECT_ID = "6f6a4b8e-1c2d-4e5f-8a9b-0c1d2e3f4a5b";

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
    @DisplayName("given_sentFolderCheckFails_should_reportUnavailableAndSkipSync")
    void given_sentFolderCheckFails_should_reportUnavailableAndSkipSync() throws Exception {
      // Arrange
      Store store = givenStore();
      when(store.isConnected()).thenReturn(false);
      when(store.getDefaultFolder()).thenThrow(new MessagingException("no default folder"));

      // Act
      imapService.connectionListener();

      // Assert
      assertServiceStateSaved(false);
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
  @DisplayName("Recorded reply")
  class RecordedReply {

    @BeforeEach
    void beforeEach() {
      lenient()
          .when(tenantScopedTransaction.execute(any(TxCtx.class), any(Supplier.class)))
          .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(1).get());
      lenient()
          .doAnswer(
              invocation -> {
                invocation.<Runnable>getArgument(1).run();
                return null;
              })
          .when(tenantScopedTransaction)
          .execute(any(TxCtx.class), any(Runnable.class));
    }

    private MimeMessage replyTo(String injectId) throws MessagingException {
      MimeMessage reply = spy(new MimeMessage(Session.getInstance(new Properties())));
      reply.setFrom(new InternetAddress(PLAYER));
      reply.setRecipient(Message.RecipientType.TO, new InternetAddress(USERNAME));
      reply.setSubject("Re: phishing");
      reply.setText("I clicked the link.\n[inject_id=" + injectId + "]");
      reply.setSentDate(new Date());
      reply.setHeader("Message-ID", "<reply-1@openaev.test>");
      doReturn(new Date()).when(reply).getReceivedDate();
      return reply;
    }

    private Folder inboxWith(Message message) throws MessagingException {
      Folder folder = mock(Folder.class);
      lenient().when(folder.getName()).thenReturn(INBOX_FOLDER);
      lenient().when(folder.getMessageCount()).thenReturn(1);
      lenient().when(folder.getMessages(1, 1)).thenReturn(new Message[] {message});
      return folder;
    }

    @ParameterizedTest(
        name = "given_replyToAnInjectWith{0}Mails_should_saveItWithTheNewMailCounted")
    @ValueSource(ints = {0, 2})
    void given_replyToAnInject_should_saveItWithTheNewMailCounted(int formerMails)
        throws Exception {
      // Arrange
      Inject inject = InjectFixture.getDefaultInject();
      inject.setId(INJECT_ID);
      for (int i = 0; i < formerMails; i++) {
        inject.getCommunications().add(CommunicationFixture.createDefaultCommunication(inject));
      }
      InjectTenantRef ref = mock(InjectTenantRef.class);
      when(ref.getId()).thenReturn(INJECT_ID);
      when(ref.getTenantId()).thenReturn(Tenant.DEFAULT_TENANT_UUID);
      when(injectRepository.findTenantRefById(INJECT_ID)).thenReturn(Optional.of(ref));
      when(injectRepository.findById(INJECT_ID)).thenReturn(Optional.of(inject));
      when(communicationRepository.existsByIdentifierAndInjectTenantId(
              anyString(), eq(Tenant.DEFAULT_TENANT_UUID)))
          .thenReturn(false);
      when(userRepository.findAllByEmailInIgnoreCaseAndTenantId(
              anyList(), eq(Tenant.DEFAULT_TENANT_UUID)))
          .thenReturn(List.of(UserFixture.getUser()));
      when(communicationRepository.save(any(Communication.class)))
          .thenAnswer(invocation -> invocation.getArgument(0));
      AtomicLong mailsAtSave = new AtomicLong(-1);
      when(injectRepository.save(any(Inject.class)))
          .thenAnswer(
              invocation -> {
                Inject saved = invocation.getArgument(0);
                mailsAtSave.set(saved.getCommunicationsNumber());
                return saved;
              });
      Store store = givenStore();
      Folder sentSync = emptyFolder(SENT_FOLDER);
      Folder inboxSync = inboxWith(replyTo(INJECT_ID));
      when(store.isConnected()).thenReturn(true);
      when(store.getFolder(SENT_FOLDER)).thenReturn(sentSync);
      when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxSync);

      // Act
      imapService.connectionListener();

      // Assert
      verify(injectRepository).save(inject);
      assertThat(mailsAtSave.get()).isEqualTo(formerMails + 1L);
    }
  }
}
