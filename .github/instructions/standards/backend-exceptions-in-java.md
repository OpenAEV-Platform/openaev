# Exceptions in Java (Draft)

> Source: [Notion — Exceptions in Java (Draft)](https://app.notion.com/p/2cb8fce17f2a8094825eeb41213facf4) · Area: Back-end · Status: Draft

## References

- [Best practices and pitfalls in Java exception handling](https://dev.to/saurabhkurve/best-practices-and-pitfalls-in-java-exception-handling-37dk)
- [Java exception handling best practices](https://www.theserverside.com/blog/Coffee-Talk-Java-News-Stories-and-Opinions/Java-Exception-handling-best-practices)
- [Domain-driven challenges: how to handle exceptions](https://medium.com/@roccolangeweg/domain-driven-challenges-how-to-handle-exceptions-9c115a8cb1c9)

## What to do

### 1. When to use exceptions

Use exceptions **only for errors**:

- Invalid input
- Illegal state
- System failure (database, network)

Do not use them for normal flow or expected results.

### 2. Checked vs unchecked

Use unchecked exceptions (`RuntimeException`) by default.

Checked exceptions are allowed only for:

- IO
- External systems
- Legacy APIs

### 3. Fail fast

Validate inputs immediately.

```java
if (id == null) {
  throw new IllegalArgumentException("id must not be null");
}
```

### 4. Custom exceptions

Create custom exceptions for **business rules**.

```java
public class OrderNotFoundException extends RuntimeException {
  public OrderNotFoundException(String message) {
    super(message);
  }
}
```

A custom exception must have:

- A meaningful name
- A clear message

### 5. Exception messages

Messages **must include context**.

- Bad: `"Invalid state"`
- Good: `"Order 123 cannot be cancelled when SHIPPED"`

### 6. Wrapping exceptions

Always keep the original cause.

```java
throw new OrderProcessingException("Failed to process order", e);
```

Never drop the cause.

### 7. Logging rule (important)

**Log once, and only at the boundary.**

| Layer | Log? |
| --- | --- |
| Controller / API | Yes |
| Job / Listener | Yes |
| Service | No |
| Repository | No |

### 8. Catch specific exceptions

Do not catch `Exception` or `Throwable`.

```java
catch (IOException e) { ... }
```

**Exception to this rule:** the `execute` method of a Quartz job may catch `Exception`, only to wrap it in a `JobExecutionException` that keeps the cause (rule 6). It must not swallow or log-and-rethrow it.

```java
@Override
public void execute(JobExecutionContext context) throws JobExecutionException {
  try {
    ...
  } catch (Exception e) {
    throw new JobExecutionException(e);
  }
}
```

See the `ManagerIntegrationsSyncJob` example in [Code Standards](backend-code-standards.md).

### 9. Resource handling

Always use try-with-resources.

```java
try (Connection connection = dataSource.getConnection()) {
  ...
}
```

## Forbidden

- Swallowed exceptions
- Generic `RuntimeException`
- Logging and then rethrowing
- Exceptions used for control flow
