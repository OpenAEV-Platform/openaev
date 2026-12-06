package io.openaev.rest.reporting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.openaev.config.OpenAEVConfig;
import io.openaev.database.model.Document;
import io.openaev.database.model.Reporting;
import io.openaev.database.model.ReportingContextType;
import io.openaev.database.model.ReportingFormat;
import io.openaev.database.model.ReportingGeneration;
import io.openaev.database.model.ReportingGenerationStatus;
import io.openaev.database.model.ReportingGenerationTrigger;
import io.openaev.database.model.ReportingSchedule;
import io.openaev.database.model.ReportingSchedulePeriod;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ReportingGenerationRepository;
import io.openaev.execution.ExecutionContext;
import io.openaev.injectors.email.service.EmailService;
import io.openaev.injectors.email.service.PlatformMailSender;
import io.openaev.rest.reporting.ReportingService;
import io.openaev.scheduler.TenantScopedJobRunner;
import io.openaev.service.FileService;
import io.openaev.service.UserService;
import java.io.ByteArrayInputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

@DisplayName("Reporting schedule recipients are members of the tenant")
class ReportingScheduleRecipientMembershipTest {

  private static final Instant DUE = Instant.parse("2026-07-20T09:00:00Z");

  @Test
  @DisplayName("given_recipientNoLongerMember_should_mailOnlyTheMembers")
  void given_recipientNoLongerMember_should_mailOnlyTheMembers() throws Exception {
    // Arrange: two stored recipients, one of them is reported as outside the tenant
    ReportingService reportingService = mock(ReportingService.class);
    ReportingGenerationRepository generations = mock(ReportingGenerationRepository.class);
    EmailService emailService = mock(EmailService.class);
    FileService fileService = mock(FileService.class);
    TenantScopedJobRunner runner = mock(TenantScopedJobRunner.class);
    PlatformMailSender sender = mock(PlatformMailSender.class);
    ReportingScheduleLoader loader = mock(ReportingScheduleLoader.class);
    ReportingScheduleService service =
        new ReportingScheduleService(
            loader,
            reportingService,
            generations,
            mock(UserService.class),
            emailService,
            sender,
            fileService,
            mock(OpenAEVConfig.class),
            runner);
    when(sender.getEmail()).thenReturn("noreply@example.com");
    when(runner.supplyInTenant(anyString(), any()))
        .thenAnswer(invocation -> invocation.<Supplier<?>>getArgument(1).get());
    doAnswer(
            invocation -> {
              invocation.<Runnable>getArgument(1).run();
              return null;
            })
        .when(runner)
        .runInTenant(anyString(), any());
    ReportingSchedule schedule = scheduleOf(user("member-id", "member@example.com"));
    schedule.getRecipientUsers().add(user("detached-id", "detached@example.com"));
    when(loader.loadEnabledSchedules()).thenReturn(List.of(schedule));
    when(reportingService.recipientIdsOutsideTenant("tenant-a", schedule.getRecipientUsers()))
        .thenReturn(Set.of("detached-id"));
    ReportingGeneration generation = new ReportingGeneration();
    generation.setId("generation-id");
    generation.setStatus(ReportingGenerationStatus.SUCCESS);
    generation.setDocument(new Document());
    when(reportingService.requestGeneration(
            "reporting-id", ReportingFormat.PDF, ReportingGenerationTrigger.SCHEDULED))
        .thenReturn(generation);
    when(generations.findWithDocumentByIdAndTenantId("generation-id", "tenant-a"))
        .thenReturn(Optional.of(generation));
    when(fileService.getFile(any(Document.class), any()))
        .thenReturn(Optional.of(new ByteArrayInputStream(new byte[0])));

    // Act
    service.runDueSchedules(DUE);

    // Assert
    @SuppressWarnings("unchecked")
    ArgumentCaptor<List<ExecutionContext>> recipients = ArgumentCaptor.forClass(List.class);
    verify(emailService)
        .sendEmail(
            any(),
            recipients.capture(),
            anyString(),
            any(),
            anyList(),
            any(),
            anyString(),
            anyString(),
            anyList());
    assertThat(recipients.getValue())
        .extracting(context -> context.getUser().getEmail())
        .containsExactly("member@example.com");
  }

  private static User user(String id, String email) {
    User user = new User();
    user.setId(id);
    user.setEmail(email);
    return user;
  }

  private static ReportingSchedule scheduleOf(User recipient) {
    Reporting reporting = new Reporting();
    reporting.setId("reporting-id");
    reporting.setName("Report");
    reporting.setContextType(ReportingContextType.PLATFORM);
    ReportingSchedule schedule = new ReportingSchedule();
    schedule.setId("schedule-id");
    schedule.setReporting(reporting);
    schedule.setName("Daily");
    schedule.setPeriod(ReportingSchedulePeriod.DAY);
    schedule.setTriggerTime("09:00");
    schedule.setFormat(ReportingFormat.PDF);
    schedule.setEnabled(true);
    schedule.setOwner(user("owner-id", "owner@example.com"));
    schedule.setTenant(new Tenant("tenant-a"));
    schedule.setRecipientUsers(new ArrayList<>(List.of(recipient)));
    schedule.setRecipientEmails(new ArrayList<>());
    return schedule;
  }
}
