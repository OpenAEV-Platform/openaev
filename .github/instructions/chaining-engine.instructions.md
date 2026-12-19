---
applyTo: "openaev-api/src/main/java/io/openaev/api/chaining/**,openaev-api/src/main/java/io/openaev/service/chaining/**,openaev-api/src/main/java/io/openaev/scheduler/jobs/QueueChainingJob.java,openaev-api/src/main/java/io/openaev/scheduler/jobs/WorkflowTimeoutJob.java,openaev-api/src/main/java/io/openaev/aop/WorkflowUpdateEvent.java,openaev-api/src/main/java/io/openaev/aop/WorkflowUpdateEventAspect.java,openaev-api/src/main/java/io/openaev/utils/ConditionUtils.java,openaev-api/src/main/java/io/openaev/rest/exception/ChainingException.java,openaev-model/src/main/java/io/openaev/database/model/Step.java,openaev-model/src/main/java/io/openaev/database/model/Workflow.java,openaev-model/src/main/java/io/openaev/database/model/Condition.java,openaev-model/src/main/java/io/openaev/database/model/ConditionStep.java,openaev-model/src/main/java/io/openaev/database/model/WorkflowState.java,openaev-model/src/main/java/io/openaev/database/model/WorkflowStateEntries.java,openaev-model/src/main/java/io/openaev/database/model/WorkflowStateEntry.java,openaev-model/src/main/java/io/openaev/database/model/StepDelayQueue.java,openaev-model/src/main/java/io/openaev/database/model/WorkflowScopeRule.java,openaev-model/src/main/java/io/openaev/database/model/ScopeVariable.java,openaev-model/src/main/java/io/openaev/database/model/InjectDependencyConditions.java,openaev-model/src/main/java/io/openaev/database/model/StepStatus.java,openaev-model/src/main/java/io/openaev/database/model/StepActionClass.java,openaev-model/src/main/java/io/openaev/database/model/WorkflowStatus.java,openaev-model/src/main/java/io/openaev/database/model/ConditionType.java,openaev-model/src/main/java/io/openaev/database/model/ConditionKeyType.java,openaev-model/src/main/java/io/openaev/database/model/MappingType.java,openaev-model/src/main/java/io/openaev/database/model/ScopeRuleSelectedMode.java,openaev-model/src/main/java/io/openaev/database/model/ContractOutputType.java,openaev-model/src/main/java/io/openaev/database/repository/StepRepository.java,openaev-model/src/main/java/io/openaev/database/repository/WorkflowRepository.java,openaev-model/src/main/java/io/openaev/database/repository/ConditionRepository.java,openaev-model/src/main/java/io/openaev/database/repository/WorkflowStateRepository.java,openaev-model/src/main/java/io/openaev/database/repository/WorkflowStateEntryRepository.java,openaev-model/src/main/java/io/openaev/database/repository/StepDelayQueueRepository.java,openaev-model/src/main/java/io/openaev/database/repository/WorkflowScopeRuleRepository.java,openaev-model/src/main/java/io/openaev/database/repository/ScopeVariableRepository.java,openaev-front/src/actions/chaining/**,openaev-front/src/admin/components/chaining/**,openaev-front/src/components/common/chaining/**"
---

# Chaining Engine — Review Rules

Background (flow, concepts, enums, packages): `chaining-engine-reference.instructions.md`.

## Coding Rules

### Architecture

- `ActionStep` is the strategy interface. Currently only `InjectExecutionStep` implements it. To add a new action type, implement `ActionStep` and register in `StepService.factoryAction()`.

### Mappers & DTOs

- Use **static mapper methods** (not MapStruct annotations) — see `ConditionMapper.toOutput()`, `StepMapper.toOutput()`.
- Frontend "Event" = Backend "Condition Tree" (root AND/OR condition + child leaf conditions). The naming mismatch is intentional — always document it in API descriptions.
- All API endpoints return DTOs, never entities.

### Services & State

- Services must be **stateless** — all state lives in `WorkflowState` (global/local) or the database.
- Global state is updated before it propagates to the local states of dependent steps.
- Queue interactions must go through `QueueChainingService` — never publish directly to RabbitMQ.
- `QueueChainingServiceCallbackRegistrar` registers consumers at `@PostConstruct`. The `StepEventService` is the proxied bean to ensure `@Transactional` works on callbacks.
- Condition evaluation logic lives in `ConditionUtils` (shared utility) — services delegate to it.

### Step Lifecycle

- Step status transitions: `TEMPLATE` → `READY` → `RUN` → `END`.
- `TEMPLATE` steps are never executed — they are blueprints cloned into `READY` steps.
- When creating a READY step, clone from template and fill content from input.
- Active step statuses are `READY` and `RUN` (see `StepService.ACTIVE_STEP_STATUS`).
- Before executing a step, always check if the workflow run has ended (`workflowService.isWorkflowEnded()`).

### Workflow Lifecycle

- Workflow status transitions: `TEMPLATE` → `RUN` → `END` (normal) or `STOP` (manual).
- `WorkflowEndService` handles timeout expiration — it force-ends workflows, steps, delay queue entries, and injects.
- Default timeout: 3600 seconds (`WorkflowService.DEFAULT_TIMEOUT_SECONDS`).
- A new execution path checks for expired workflows and ended steps.

### Conditions

- Conditions form a tree: root is `AND`/`OR` type, children are leaf comparisons (`EQ`, `NEQ`, `GT`, etc.).
- `MAPPER` type conditions map values between steps (data flow).
- `DEPEND_ON` type conditions create step dependencies (step B waits for step A).
- `ConditionFactory` creates special conditions: `executionOf()` for execution-time conditions, `dependOn()` for step dependencies.

### Queue & Scheduling

- Two RabbitMQ queues configured in `application.properties`: `workflows-ready` and `workflows-update`.
- `QueueChainingJob` is a Quartz job (`@DisallowConcurrentExecution`) that polls `StepDelayQueue` for time-delayed steps.
- `WorkflowTimeoutJob` is a Quartz job that periodically checks for expired workflow runs.
- Time conditions use `StepDelayQueueService.pushStepTemplateIntoStepDelayQueue()` — never use `Thread.sleep()`.

### External Updates (AOP)

- `@WorkflowUpdateEvent` annotation on inject-related methods triggers the `WorkflowUpdateEventAspect`.
- The aspect extracts inject/expectation IDs via SpEL expressions and hands them to `WorkflowUpdateEventPublisher`, which publishes `ExternalUpdateEvent` to the update queue and keeps the events the queue refused for a later retry.
- The step lookup and each event's tenant are read on the caller's transaction, moved to the tenant that owns each inject (`WorkflowOwnerScope`), so the engine is reached whatever the caller's scope. The annotation therefore only works on a method that runs inside a transaction. A method with no transaction of its own (such as the batched callback handler, `NOT_SUPPORTED`) must not carry the annotation: it calls `WorkflowUpdateEventPublisher` from a transaction scoped to the injects' tenant, after its own writes are committed.
- This is how inject status changes (from executors or human validation) flow back into the chaining engine.

### Scope

- `ScopeService` resolves valid assets by applying allowlist/denylist rules from `WorkflowScopeRule`.
- Rules can target individual assets or asset groups.
- Exclusions (denylist) apply after inclusions (allowlist).
- `ScopeVariable` entities provide named variables for scope rules.

### Testing

- Tests exist at multiple levels: unit tests, integration tests, repository tests.
- Key test classes: `StepServiceTest`, `ConditionServiceTest`, `WorkflowServiceTest`, `ChainingIntegrationTest`, `StepEventServiceTest`, `WorkflowEndServiceTest`, `ScopeServiceTest`, `QueueChainingServiceTest`.
- Fixtures: `WorkflowFixture`, composers: `WorkflowComposer`, `ConditionComposer`.
- Always test timeout guards (workflow ended checks) when adding new execution paths.

---

## Anti-Patterns (Never Do)

- ❌ Publishing directly to RabbitMQ without going through `QueueChainingService`.
- ❌ Using `Thread.sleep()` for time delays — use `StepDelayQueueService`.
- ❌ Skipping the feature flag check in new endpoints.
- ❌ Executing a step without checking `workflowService.isWorkflowEnded()`.
- ❌ Returning JPA entities from controllers — always use DTOs.
- ❌ Resolving the tenant inside a service: resolve it in the API layer and pass it as an argument.
- ❌ Adding conditions without linking them to a step via `ConditionStep`.
- ❌ Creating a READY step without cloning from a TEMPLATE step.
- ❌ Skipping condition evaluation before step execution.

---

## REST API Paths

| Controller | Base Path | Description |
|---|---|---|
| `StepApi` | `/{tenant}/steps` | CRUD step templates |
| `ConditionApi` | `/{tenant}/conditions` | CRUD condition trees |
| `WorkflowApi` | `/{tenant}/workflows` | Workflow configuration, valid assets |

All endpoints use `@AccessControl` with appropriate `Action` and `ResourceType`.
