# Debugging Hibernate

> Source: [Notion — Debugging Hibernate](https://app.notion.com/p/26c8fce17f2a800c8fb8c4b8d239cf42) · Area: Databases / Search Engine · Status: Mandatory

To see the SQL queries that Hibernate generates, add these properties to your properties file. They are commented out by default, so uncomment the ones you need:

```properties
# spring.jpa.show-sql=true
# spring.jpa.properties.hibernate.format_sql=true
# logging.level.org.hibernate.stat=DEBUG
# spring.jpa.properties.hibernate.generate_statistics=true
```
