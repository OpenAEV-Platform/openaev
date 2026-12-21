package io.openaev.injectors.email.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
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
import jakarta.mail.Session;
import jakarta.mail.Store;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.env.Environment;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
@DisplayName("IMAP recorded mail")
class ImapServiceRecordedMailTest {

  private static final String MAILBOX = "mailbox@openaev.test";
  private static final String PLAYER = "player@openaev.test";
  private static final String SENT_FOLDER = "Sent";
  private static final String INBOX_FOLDER = "INBOX";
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
    ReflectionTestUtils.setField(imapService, "username", MAILBOX);
    ReflectionTestUtils.setField(imapService, "sentFolder", SENT_FOLDER);
    ReflectionTestUtils.setField(imapService, "inboxFolders", List.of(INBOX_FOLDER));

    // Pass-through, so the reads and writes of the sync run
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

  private Folder folderWith(String name, Message... messages) throws Exception {
    Folder folder = mock(Folder.class);
    lenient().when(folder.getName()).thenReturn(name);
    lenient().when(folder.getMessageCount()).thenReturn(messages.length);
    lenient().when(folder.getMessages(1, messages.length)).thenReturn(messages);
    return folder;
  }

  private MimeMessage replyTo(String injectId) throws Exception {
    MimeMessage reply = spy(new MimeMessage(Session.getInstance(new Properties())));
    reply.setFrom(new InternetAddress(PLAYER));
    reply.setRecipient(Message.RecipientType.TO, new InternetAddress(MAILBOX));
    reply.setSubject("Re: phishing");
    reply.setText("I clicked the link.\n[inject_id=" + injectId + "]");
    reply.setSentDate(new Date());
    reply.setHeader("Message-ID", "<reply-1@openaev.test>");
    doReturn(new Date()).when(reply).getReceivedDate();
    return reply;
  }

  @ParameterizedTest(name = "given_replyToAnInjectWith{0}Mails_should_saveItWithTheNewMailCounted")
  @ValueSource(ints = {0, 2})
  void given_replyToAnInject_should_saveItWithTheNewMailCounted(int formerMails) throws Exception {
    // Arrange: the inject was loaded with its former mails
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
    Store store = mock(Store.class);
    ReflectionTestUtils.setField(imapService, "imapStore", store);
    when(store.isConnected()).thenReturn(true);
    Folder sentFolder = folderWith(SENT_FOLDER);
    Folder inboxFolder = folderWith(INBOX_FOLDER, replyTo(INJECT_ID));
    when(store.getFolder(SENT_FOLDER)).thenReturn(sentFolder);
    when(store.getFolder(INBOX_FOLDER)).thenReturn(inboxFolder);

    // Act
    imapService.connectionListener();

    // Assert: the inject is saved for the live update with the new mail counted
    verify(injectRepository).save(inject);
    assertThat(mailsAtSave.get()).isEqualTo(formerMails + 1L);
  }
}
