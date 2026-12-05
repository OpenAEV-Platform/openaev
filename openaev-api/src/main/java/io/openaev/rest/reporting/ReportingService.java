package io.openaev.rest.reporting;

import static io.openaev.utils.TxCtxScopeUtils.tenantIdsFromHTTPCtx;
import static io.openaev.utils.pagination.PaginationUtils.buildPaginationJPA;

import io.openaev.config.TenantWriteScopeResolver;
import io.openaev.context.TxCtx;
import io.openaev.database.model.Action;
import io.openaev.database.model.Document;
import io.openaev.database.model.Reporting;
import io.openaev.database.model.ReportingContextType;
import io.openaev.database.model.ReportingFormat;
import io.openaev.database.model.ReportingGeneration;
import io.openaev.database.model.ReportingGenerationStatus;
import io.openaev.database.model.ReportingGenerationTrigger;
import io.openaev.database.model.ReportingSchedule;
import io.openaev.database.model.ResourceType;
import io.openaev.database.model.Tenant;
import io.openaev.database.model.User;
import io.openaev.database.repository.ReportingGenerationRepository;
import io.openaev.database.repository.ReportingRepository;
import io.openaev.database.repository.ReportingScheduleRepository;
import io.openaev.rest.document.DocumentService;
import io.openaev.rest.exception.BadRequestException;
import io.openaev.rest.exception.ElementNotFoundException;
import io.openaev.rest.reporting.form.ReportingScheduleInput;
import io.openaev.rest.reporting.service.ReportingRenderer;
import io.openaev.service.GrantService;
import io.openaev.service.PermissionService;
import io.openaev.service.UserService;
import io.openaev.service.tenants.TenantUserService;
import io.openaev.utils.pagination.SearchPaginationInput;
import jakarta.persistence.criteria.Predicate;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

@Slf4j
@Service
@RequiredArgsConstructor
public class ReportingService {

  /**
   * RBAC resource type of each reporting subject. PLATFORM is absent on purpose: platform-wide
   * reportings have no subject entity, the REPORTINGS capabilities (checked by the API layer) are
   * their only gate.
   */
  private static final Map<ReportingContextType, ResourceType> SUBJECT_RESOURCE_TYPES =
      Map.of(
          ReportingContextType.SIMULATION, ResourceType.SIMULATION,
          ReportingContextType.SCENARIO, ResourceType.SCENARIO,
          ReportingContextType.ATOMIC_TESTING, ResourceType.ATOMIC_TESTING,
          ReportingContextType.ENDPOINT, ResourceType.ASSET,
          ReportingContextType.ASSET_GROUP, ResourceType.ASSET_GROUP,
          ReportingContextType.PLAYER, ResourceType.PLAYER,
          ReportingContextType.TEAM, ResourceType.TEAM);

  /** Subject types whose visibility can come from per-resource grants (scenario-like RBAC). */
  private static final EnumSet<ReportingContextType> GRANT_MANAGED_CONTEXT_TYPES =
      EnumSet.of(
          ReportingContextType.SIMULATION,
          ReportingContextType.SCENARIO,
          ReportingContextType.ATOMIC_TESTING);

  private final ReportingRepository reportingRepository;
  private final ReportingGenerationRepository reportingGenerationRepository;
  private final ReportingScheduleRepository reportingScheduleRepository;
  private final UserService userService;
  private final TenantUserService tenantUserService;
  private final DocumentService documentService;
  private final ReportingRenderer reportingRenderer;
  private final PermissionService permissionService;
  private final GrantService grantService;
  private final TenantWriteScopeResolver writeScopeResolver;

  // -- SEARCH --

  /**
   * Retrieves a paginated list of {@link Reporting} entities according to the provided pagination
   * input.
   *
   * @param ctx the request scope
   * @param searchPaginationInput the pagination and filtering input
   * @return a {@link Page} of {@link Reporting} entities
   */
  @Transactional(readOnly = true)
  public Page<Reporting> reportings(
      @NotNull final TxCtx ctx, @NotNull final SearchPaginationInput searchPaginationInput) {
    // RBAC: never list a reporting whose subject the user cannot read (a scenario reporting
    // must stay invisible to users without access to that scenario).
    Specification<Reporting> accessSpecification =
        subjectAccessSpecification(ctx, this.userService.currentUser());
    Page<Reporting> reportings =
        buildPaginationJPA(
            (specification, pageable) ->
                this.reportingRepository.findAll(accessSpecification.and(specification), pageable),
            searchPaginationInput,
            Reporting.class);
    withHistoryLoaded(reportings.getContent());
    return reportings;
  }

  /**
   * Lists the reportings built around a given subject, most recently updated first.
   *
   * @param ctx the request scope
   * @param contextType the subject type
   * @param contextId the subject id; null for PLATFORM-wide reportings
   * @return the matching {@link Reporting} entities
   */
  @Transactional(readOnly = true)
  public List<Reporting> reportingsByContext(
      @NotNull final TxCtx ctx,
      @NotNull final ReportingContextType contextType,
      final String contextId) {
    // Checked before the read, so the reportings can come from any tenant of the scope.
    checkSubjectAccessInScope(ctx, contextType, contextId);
    if (contextId == null || contextId.isBlank()) {
      return withHistoryLoaded(
          this.reportingRepository.findAllByContextTypeAndContextIdIsNullOrderByUpdatedAtDesc(
              contextType));
    }
    return withHistoryLoaded(
        this.reportingRepository.findAllByContextTypeAndContextIdOrderByUpdatedAtDesc(
            contextType, contextId));
  }

  // -- CREATE --

  /**
   * Creates a new {@link Reporting} template, attributed to the single tenant of the request's
   * write scope (the tenant is set explicitly before save).
   *
   * @param ctx the request's tenant write scope
   * @param reporting the {@link Reporting} to save
   * @return the saved {@link Reporting}
   */
  @Transactional
  public Reporting createReporting(final TxCtx ctx, @NotNull final Reporting reporting) {
    reporting.setTenant(new Tenant(writeScopeResolver.tenantForWrite(ctx, null)));
    checkSubjectAccess(reporting);
    return this.reportingRepository.save(reporting);
  }

  // -- READ --

  /**
   * Retrieves a single {@link Reporting} by id within the current tenant.
   *
   * @param id the reporting id
   * @return the {@link Reporting}
   * @throws ElementNotFoundException if no reporting is found with the given id
   */
  @Transactional(readOnly = true)
  public Reporting reporting(@NotBlank final String id) {
    Reporting reporting = resolveReporting(id);
    checkSubjectAccess(reporting);
    withHistoryLoaded(List.of(reporting));
    return reporting;
  }

  // -- UPDATE --

  /**
   * Updates an existing {@link Reporting} template.
   *
   * @param reporting the {@link Reporting} to update
   * @return the updated {@link Reporting}
   */
  @Transactional
  public Reporting updateReporting(@NotNull final Reporting reporting) {
    // The context may have been repointed by the update input: the NEW subject must be
    // readable too (the previous one was checked when the reporting was resolved).
    checkSubjectAccess(reporting);
    return this.reportingRepository.save(reporting);
  }

  // -- DELETE --

  /**
   * Deletes a {@link Reporting} template with its generations and schedules (cascade).
   *
   * @param id the reporting id
   * @throws ElementNotFoundException if no reporting is found with the given id
   */
  @Transactional
  public void deleteReporting(@NotBlank final String id) {
    Reporting reporting = resolveReporting(id);
    checkSubjectAccess(reporting);
    this.reportingRepository.delete(reporting);
  }

  // -- GENERATIONS --

  /**
   * Persists a PENDING {@link ReportingGeneration} for the given reporting and hands it to the
   * {@link ReportingRenderer} under the current user's identity. The rendering engine is
   * asynchronous by contract (the real renderer dispatches the browser work after commit); the
   * returned generation reflects the state after the renderer dispatch.
   *
   * @param reportingId the reporting to generate
   * @param format the requested output format; falls back to the reporting default when null
   * @param trigger what initiated the generation (manual or scheduled)
   * @return the persisted {@link ReportingGeneration}
   */
  @Transactional
  public ReportingGeneration requestGeneration(
      @NotBlank final String reportingId,
      final ReportingFormat format,
      @NotNull final ReportingGenerationTrigger trigger) {
    // Delegates to the shared non-transactional body (never to the @Transactional sibling:
    // an intra-class call would bypass the Spring proxy).
    return doRequestGeneration(reportingId, format, trigger, this.userService.currentUserOrNull());
  }

  /**
   * Same as {@link #requestGeneration(String, ReportingFormat, ReportingGenerationTrigger)} but
   * with an explicit acting user; scheduled executions must pass the schedule owner since they run
   * outside an authenticated request.
   *
   * @param reportingId the reporting to generate
   * @param format the requested output format; falls back to the reporting default when null
   * @param trigger what initiated the generation (manual or scheduled)
   * @param actingUser the identity the render runs under
   * @return the persisted {@link ReportingGeneration}
   */
  @Transactional
  public ReportingGeneration requestGeneration(
      @NotBlank final String reportingId,
      final ReportingFormat format,
      @NotNull final ReportingGenerationTrigger trigger,
      final User actingUser) {
    return doRequestGeneration(reportingId, format, trigger, actingUser);
  }

  /** Shared body of the two transactional entry points above. */
  private ReportingGeneration doRequestGeneration(
      final String reportingId,
      final ReportingFormat format,
      final ReportingGenerationTrigger trigger,
      final User actingUser) {
    Reporting reporting = resolveReporting(reportingId);
    // The render runs under the acting user's identity (their token authenticates every data
    // fetch), so the subject must be readable by that user - both for manual generations and
    // for scheduled ones (owner identity), including owners whose access was revoked since.
    if (actingUser != null) {
      checkSubjectAccess(reporting, actingUser);
    }
    ReportingGeneration generation = new ReportingGeneration();
    generation.setReporting(reporting);
    // A generation always belongs to its parent reporting's tenant, never a possibly different
    // write scope.
    generation.setTenant(reporting.getTenant());
    generation.setFormat(format != null ? format : reporting.getDefaultFormat());
    generation.setGenerationTrigger(trigger);
    generation.setStatus(ReportingGenerationStatus.PENDING);
    ReportingGeneration saved = this.reportingGenerationRepository.save(generation);
    this.reportingRenderer.render(saved, actingUser);
    return saved;
  }

  /**
   * Lists the generations of a reporting, most recent first.
   *
   * @param reportingId the reporting id
   * @return the {@link ReportingGeneration} entities
   */
  @Transactional(readOnly = true)
  public List<ReportingGeneration> generations(@NotBlank final String reportingId) {
    Reporting reporting = resolveReporting(reportingId);
    checkSubjectAccess(reporting);
    return this.reportingGenerationRepository.findAllByReportingIdOrderByCreatedAtDesc(reportingId);
  }

  /**
   * Retrieves a single {@link ReportingGeneration} by id within the current tenant.
   *
   * @param generationId the generation id
   * @return the {@link ReportingGeneration}
   * @throws ElementNotFoundException if no generation is found with the given id
   */
  @Transactional(readOnly = true)
  public ReportingGeneration generation(@NotBlank final String generationId) {
    ReportingGeneration generation = resolveGeneration(generationId);
    checkSubjectAccess(generation.getReporting());
    return generation;
  }

  /**
   * Deletes a {@link ReportingGeneration} together with its underlying document.
   *
   * @param generationId the generation id
   * @throws ElementNotFoundException if no generation is found with the given id
   */
  @Transactional
  public void deleteGeneration(@NotBlank final String generationId) {
    ReportingGeneration generation = resolveGeneration(generationId);
    checkSubjectAccess(generation.getReporting());
    Document document = generation.getDocument();
    this.reportingGenerationRepository.delete(generation);
    if (document != null) {
      // NOT the generic deleteDocument: report outputs are read-only on the documents surface,
      // its guard would reject the document and, thrown inside this transaction, mark it
      // rollback-only (UnexpectedRollbackException at commit). This dedicated path deletes the
      // row and best-effort removes the stored file.
      this.documentService.deleteReportingGenerationOutput(document.getId());
    }
  }

  /**
   * Returns a successful generation ready for its document to be downloaded: it resolves the
   * generation, checks read access to the subject, and rejects a non-successful or document-less
   * generation. The download route needs the generation itself (not only its document) to serve the
   * object under the generation's tenant, the owner of the report output's lifecycle.
   *
   * @param generationId the generation id
   * @return the successful {@link ReportingGeneration} carrying a non-null document
   * @throws BadRequestException if the generation is not in SUCCESS status
   * @throws ElementNotFoundException if the generation or its document is missing
   */
  @Transactional(readOnly = true)
  public ReportingGeneration successfulGeneration(@NotBlank final String generationId) {
    return resolveSuccessfulGeneration(generationId);
  }

  /**
   * Shared body of {@link #successfulGeneration(String)} and {@link #generationDocument(String)}.
   * It carries no {@code @Transactional}: both entry points are annotated, and one calling the
   * other inside the class would bypass the proxy and run outside the transaction they declare.
   */
  private ReportingGeneration resolveSuccessfulGeneration(final String generationId) {
    ReportingGeneration generation = resolveGeneration(generationId);
    // The produced document contains the subject's actual data: downloading it requires read
    // access to the subject, exactly like reading the reporting itself.
    checkSubjectAccess(generation.getReporting());
    if (!ReportingGenerationStatus.SUCCESS.equals(generation.getStatus())) {
      throw new BadRequestException("Generation is not successful: " + generationId);
    }
    if (generation.getDocument() == null) {
      throw new ElementNotFoundException("Generation has no document: " + generationId);
    }
    return generation;
  }

  /**
   * Returns the stored {@link Document} of a successful generation, for download streaming.
   *
   * @param generationId the generation id
   * @return the produced {@link Document}
   * @throws BadRequestException if the generation is not in SUCCESS status
   * @throws ElementNotFoundException if the generation or its document is missing
   */
  @Transactional(readOnly = true)
  public Document generationDocument(@NotBlank final String generationId) {
    return resolveSuccessfulGeneration(generationId).getDocument();
  }

  // -- SCHEDULES --

  /**
   * Creates a {@link ReportingSchedule} on a reporting, owned by the current user.
   *
   * @param reportingId the reporting to schedule
   * @param input the schedule definition
   * @return the saved {@link ReportingSchedule}
   */
  @Transactional
  public ReportingSchedule createSchedule(
      @NotBlank final String reportingId, @NotNull final ReportingScheduleInput input) {
    Reporting reporting = resolveReporting(reportingId);
    checkSubjectAccess(reporting);
    ReportingSchedule schedule = new ReportingSchedule();
    schedule.setReporting(reporting);
    // A schedule always belongs to its parent reporting's tenant, never a possibly different write
    // scope.
    schedule.setTenant(reporting.getTenant());
    schedule.setOwner(this.userService.currentUser());
    applyScheduleInput(schedule, input);
    return this.reportingScheduleRepository.save(schedule);
  }

  /**
   * Updates a {@link ReportingSchedule} of a reporting.
   *
   * @param reportingId the parent reporting id
   * @param scheduleId the schedule id
   * @param input the new schedule definition
   * @return the updated {@link ReportingSchedule}
   * @throws ElementNotFoundException if the schedule does not exist or belongs to another reporting
   */
  @Transactional
  public ReportingSchedule updateSchedule(
      @NotBlank final String reportingId,
      @NotBlank final String scheduleId,
      @NotNull final ReportingScheduleInput input) {
    ReportingSchedule schedule = resolveSchedule(reportingId, scheduleId);
    checkSubjectAccess(schedule.getReporting());
    applyScheduleInput(schedule, input);
    return this.reportingScheduleRepository.save(schedule);
  }

  /**
   * Deletes a {@link ReportingSchedule} of a reporting.
   *
   * @param reportingId the parent reporting id
   * @param scheduleId the schedule id
   * @throws ElementNotFoundException if the schedule does not exist or belongs to another reporting
   */
  @Transactional
  public void deleteSchedule(
      @NotBlank final String reportingId, @NotBlank final String scheduleId) {
    ReportingSchedule schedule = resolveSchedule(reportingId, scheduleId);
    checkSubjectAccess(schedule.getReporting());
    this.reportingScheduleRepository.delete(schedule);
  }

  // -- INTERNAL: SUBJECT RBAC --

  /**
   * Enforces that the current user can read the subject a reporting is built around: a user without
   * access to a scenario must never see (or generate, or download) a reporting about that scenario.
   * Platform-wide reportings (no subject) are gated by the REPORTINGS capabilities alone, which the
   * API layer already verified. The check is taken in the reporting's own tenant, which can be any
   * tenant of the request scope.
   *
   * @param reporting the reporting whose subject is checked
   * @throws AccessDeniedException when the subject is not readable by the current user
   */
  private void checkSubjectAccess(final Reporting reporting) {
    checkSubjectAccess(reporting, this.userService.currentUser());
  }

  /**
   * Same as {@link #checkSubjectAccess(Reporting)} for an explicit user (scheduled generations run
   * under the schedule owner's identity).
   */
  private void checkSubjectAccess(final Reporting reporting, @NotNull final User user) {
    ReportingContextType contextType = reporting.getContextType();
    String contextId = reporting.getContextId();
    requireSubjectAccess(
        this.permissionService.holdsInTenant(
            reporting.getTenant().getId(),
            user,
            caller -> subjectReadable(contextType, contextId, caller)),
        contextType,
        contextId);
  }

  /**
   * Same as {@link #checkSubjectAccess(Reporting)} before any reporting is read: the reportings can
   * then come from any tenant of the scope, so the subject must be readable in each of them.
   */
  private void checkSubjectAccessInScope(
      final TxCtx ctx, final ReportingContextType contextType, final String contextId) {
    requireSubjectAccess(
        this.permissionService.holdsInScope(
            ctx,
            this.userService.currentUser(),
            caller -> subjectReadable(contextType, contextId, caller)),
        contextType,
        contextId);
  }

  /** Whether the user can read the subject; a platform-wide reporting has none to check. */
  private boolean subjectReadable(
      final ReportingContextType contextType, final String contextId, @NotNull final User user) {
    ResourceType subjectType = contextType == null ? null : SUBJECT_RESOURCE_TYPES.get(contextType);
    if (subjectType == null || !StringUtils.hasText(contextId)) {
      // PLATFORM reporting (or subject-less legacy row): no subject to check, but the caller
      // needs the REPORTINGS capability in this reporting's own tenant. The caller decides
      // inside holdsInTenant/holdsInScope, which give the user with its rights in the tenant under
      // decision, so the capability check below lands there.
      return this.permissionService.hasCapabilityPermission(user, ResourceType.REPORT, Action.READ);
    }
    return this.permissionService.hasPermission(
        user, Optional.empty(), contextId, subjectType, Action.READ);
  }

  private static void requireSubjectAccess(
      final boolean allowed, final ReportingContextType contextType, final String contextId) {
    if (!allowed) {
      throw new AccessDeniedException(
          "Access denied to the subject of this reporting: " + contextType + " " + contextId);
    }
  }

  /**
   * Search-time counterpart of {@link #checkSubjectAccess(Reporting)}: a JPA specification keeping
   * only the reportings whose subject the user can read in the reporting's own tenant, one branch
   * per tenant of the request scope.
   */
  private Specification<Reporting> subjectAccessSpecification(
      @NotNull final TxCtx ctx, @NotNull final User user) {
    Specification<Reporting> readable = (root, query, cb) -> cb.disjunction();
    for (String tenantId : tenantIdsFromHTTPCtx(ctx)) {
      readable = readable.or(subjectAccessSpecification(tenantId, user));
    }
    return readable;
  }

  /**
   * The reportings of one tenant whose subject the user can read there. Mirrors the platform RBAC
   * model: admin/BYPASS see everything; capability holders see every reporting of the covered
   * subject type; open subject types (players, teams) are visible to all; grant-based subject types
   * (scenario, simulation, atomic testing) fall back to the user's read grants.
   */
  private Specification<Reporting> subjectAccessSpecification(
      @NotNull final String tenantId, @NotNull final User user) {
    Specification<Reporting> inTenant =
        (root, query, cb) -> cb.equal(root.get("tenant").get("id"), tenantId);
    if (this.permissionService.holdsInTenant(
        tenantId, user, this.permissionService::hasUserAdminPrivileges)) {
      return inTenant;
    }
    List<ReportingContextType> visibleTypes = new ArrayList<>();
    List<ReportingContextType> grantFilteredTypes = new ArrayList<>();
    for (Map.Entry<ReportingContextType, ResourceType> entry : SUBJECT_RESOURCE_TYPES.entrySet()) {
      ReportingContextType contextType = entry.getKey();
      ResourceType subjectType = entry.getValue();
      if (PermissionService.isOpenResource(subjectType, Action.READ)
          || this.permissionService.holdsInTenant(
              tenantId,
              user,
              caller ->
                  this.permissionService.hasCapabilityPermission(
                      caller, subjectType, Action.READ))) {
        visibleTypes.add(contextType);
      } else if (GRANT_MANAGED_CONTEXT_TYPES.contains(contextType)) {
        grantFilteredTypes.add(contextType);
      }
    }
    List<String> grantedIds =
        grantFilteredTypes.isEmpty()
            ? List.of()
            : this.grantService.findReadGrantedResourceIds(user);
    // Platform-wide reportings carry no subject: visible only where the user holds the
    // REPORTINGS capability in this tenant, decided here once rather than inside the predicate
    // once per matched row.
    boolean platformWideVisible =
        this.permissionService.holdsInTenant(
            tenantId,
            user,
            caller ->
                this.permissionService.hasCapabilityPermission(
                    caller, ResourceType.REPORT, Action.SEARCH));
    return inTenant.and(
        (root, query, cb) -> {
          List<Predicate> anyOf = new ArrayList<>();
          if (platformWideVisible) {
            anyOf.add(cb.isNull(root.get("contextId")));
          }
          if (!visibleTypes.isEmpty()) {
            // A subject-less row (no contextId) of an otherwise-visible type is not a real
            // subject the type's own visibility decides: subjectReadable decides it like a
            // platform-wide reporting instead, on platformWideVisible above, so it must not also
            // match here through an open or capability-visible subject type.
            anyOf.add(
                cb.and(
                    root.get("contextType").in(visibleTypes), cb.isNotNull(root.get("contextId"))));
          }
          if (!grantFilteredTypes.isEmpty() && !grantedIds.isEmpty()) {
            anyOf.add(
                cb.and(
                    root.get("contextType").in(grantFilteredTypes),
                    root.get("contextId").in(grantedIds)));
          }
          return cb.or(anyOf.toArray(new Predicate[0]));
        });
  }

  // -- INTERNAL --

  /**
   * Loads the generations and schedules of the reportings inside the scoped transaction. The
   * reporting endpoints return the raw entity, serialized open-in-view after the commit, when a
   * lazy load of either collection fails closed to an empty array.
   */
  private List<Reporting> withHistoryLoaded(final List<Reporting> reportings) {
    if (!reportings.isEmpty()) {
      List<String> ids = reportings.stream().map(Reporting::getId).toList();
      this.reportingRepository.findAllByIdInFetchingGenerations(ids);
      this.reportingRepository.findAllByIdInFetchingSchedules(ids);
    }
    return reportings;
  }

  private Reporting resolveReporting(final String id) {
    // Plain findById: reportings is tenant-active, so the statement inspector already scopes
    // this read to the request's TxCtx on both routes.
    return this.reportingRepository
        .findById(id)
        .orElseThrow(() -> new ElementNotFoundException("Reporting not found with id: " + id));
  }

  private ReportingGeneration resolveGeneration(final String id) {
    return this.reportingGenerationRepository
        .findById(id)
        .orElseThrow(
            () -> new ElementNotFoundException("Reporting generation not found with id: " + id));
  }

  private ReportingSchedule resolveSchedule(final String reportingId, final String scheduleId) {
    ReportingSchedule schedule =
        this.reportingScheduleRepository
            .findById(scheduleId)
            .orElseThrow(
                () ->
                    new ElementNotFoundException(
                        "Reporting schedule not found with id: " + scheduleId));
    if (!schedule.getReporting().getId().equals(reportingId)) {
      throw new ElementNotFoundException(
          "Reporting schedule " + scheduleId + " does not belong to reporting " + reportingId);
    }
    return schedule;
  }

  private void applyScheduleInput(
      final ReportingSchedule schedule, final ReportingScheduleInput input) {
    schedule.setName(input.getName());
    schedule.setPeriod(input.getPeriod());
    schedule.setTriggerTime(input.getTriggerTime());
    if (input.getFormat() != null) {
      schedule.setFormat(input.getFormat());
    }
    if (input.getEnabled() != null) {
      schedule.setEnabled(input.getEnabled());
    }
    if (input.getRecipientUserIds() != null) {
      schedule.setRecipientUsers(
          new ArrayList<>(
              membersOfTenant(
                  schedule.getReporting().getTenant().getId(),
                  input.getRecipientUserIds(),
                  schedule.getRecipientUsers())));
    } else if (!schedule.getRecipientUsers().isEmpty()) {
      // Recipients stay as stored, minus the users who are not members of the tenant.
      schedule.setRecipientUsers(
          new ArrayList<>(
              this.tenantUserService.findMembers(
                  schedule.getReporting().getTenant().getId(),
                  schedule.getRecipientUsers().stream().map(User::getId).distinct().toList())));
    }
    if (input.getRecipientEmails() != null) {
      schedule.setRecipientEmails(new ArrayList<>(input.getRecipientEmails()));
    }
  }

  /**
   * The users named by id that are members of the tenant. An id that is not a member is dropped
   * when it is already one of the current recipients; any other id that is not a member (or is
   * unknown) answers 404.
   */
  private List<User> membersOfTenant(
      final String tenantId, final List<String> userIds, final List<User> currentRecipients) {
    List<String> distinctIds = userIds.stream().filter(StringUtils::hasText).distinct().toList();
    List<User> members = this.tenantUserService.findMembers(tenantId, distinctIds);
    Set<String> known =
        Stream.concat(
                members.stream().map(User::getId), currentRecipients.stream().map(User::getId))
            .collect(Collectors.toSet());
    if (!known.containsAll(distinctIds)) {
      throw new ElementNotFoundException("User not found");
    }
    return members;
  }

  /**
   * The ids, among these recipients, of the users who are not members of the tenant: one query.
   * Used when a schedule is sent.
   */
  public Set<String> recipientIdsOutsideTenant(final String tenantId, final List<User> recipients) {
    List<String> ids = recipients.stream().map(User::getId).distinct().toList();
    Set<String> members =
        this.tenantUserService.findMembers(tenantId, ids).stream()
            .map(User::getId)
            .collect(Collectors.toSet());
    return ids.stream().filter(id -> !members.contains(id)).collect(Collectors.toSet());
  }
}
