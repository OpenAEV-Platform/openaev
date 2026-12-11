# Database Procedure

> Source: [Notion — Database Procedure](https://app.notion.com/p/1c48fce17f2a801a8d4fc287b901b3c3) · Area: Databases / Search Engine · Status: Mandatory

## Generate a dump from Staging / Pre-release

Reference: [pgAdmin backup dialog](https://www.pgadmin.org/docs/pgadmin4/development/backup_dialog.html)

### Staging

1. Log in to the staging pgAdmin instance:
   - Get the pgAdmin credentials from the team password manager.
   - Select the customer testing server.
   - Get the password of the `openaev` user (the database owner) from the team password manager.
2. Generate a backup:
   - Right-click the `openaev` database.
   - Click **Backup**.
   - Fill in the filename, the encoding and the role. Choose **openaev** as the role: it owns the database, so it has the permissions.
   - Choose the options you need (see the [pgAdmin backup dialog](https://www.pgadmin.org/docs/pgadmin4/development/backup_dialog.html) documentation).
   - Click **Backup**.
3. Retrieve the generated dump.

### Pre-release

- Connect to the pre-release pgAdmin instance.
- Open the server under **Server group**.
- Create the backup the same way as in Staging.

## Restore a dump

### Podman

1. Install Podman Desktop. This also sets up the Podman machine (WSL backend).
2. Install `podman-compose`. You need it if you use a `docker-compose.yml` file.
3. Go to the directory that contains your `docker-compose.yml`.
4. Start the container(s) you need:

   ```bash
   podman-compose up service1
   ```

   Or start them detached:

   ```bash
   podman compose up -d
   ```

5. Copy the dump from your local machine into the PostgreSQL container:

   ```bash
   podman cp your_dump.dump container-name:/tmp/your_dump.dump
   ```

   - Use the container name (e.g. `openaev-dev-pgsql`) rather than the ID. Both work, but the name is easier.
   - Make sure the dump format works with `pg_restore` (custom or directory format).

6. Enter the container:

   ```bash
   podman exec -it container-name bash
   ```

7. Switch to the `postgres` user. The `-` makes sure the correct environment variables are loaded.

   ```bash
   su - postgres
   ```

8. Restore the database:

   ```bash
   pg_restore -U openaev -d openaev -1 /tmp/your_dump.dump
   ```

### Docker

1. In the Docker dashboard, click the pgsql container of your dev stack, then open the **Files** tab.
2. Copy your dump file to `/tmp`. You can also do it from the command line:

   ```powershell
   docker cp C:\Users\$users\Downloads\backup-test-sql openaev-dev-pgsql:/tmp/
   ```

3. Open the **Exec** tab, switch to the `postgres` user, then start the psql client as the `openaev` user:

   ```bash
   su postgres
   psql -U openaev
   ```

4. Drop the existing schema, then recreate an empty one:

   ```sql
   drop schema if exists public cascade;
   create schema public;
   alter schema public owner to openaev;
   exit;
   ```

5. Run one of the following commands:

   ```bash
   pg_restore -U openaev -d openaev -1 /tmp/backup-test.sql
   ```

   ```bash
   psql -U openaev -d openaev < /tmp/backup-test.sql
   ```

6. You can now use the data from the dump.

## Frequent errors

- **No `public` schema**: create a `public` schema.
- **No `openaev` role**: create the `openaev` role.
- **Extension `hstore` does not exist**: try regenerating the dump with other options, creating the `hstore` extension, or restarting your machine. See [this Stack Overflow answer](https://stackoverflow.com/questions/66771462/hstore-error-restoring-postgres-using-pg-restore-how-to-fix).
- **Permission errors**: check and grant privileges:

  ```sql
  SELECT grantee, privilege_type FROM information_schema.role_table_grants WHERE table_schema = 'public';
  GRANT USAGE ON SCHEMA public TO postgres;
  GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO postgres;
  GRANT USAGE ON SCHEMA public TO PUBLIC;
  ```

## pgAdmin

Reference PR: [OpenBAS-Platform/openbas#1789](https://github.com/OpenBAS-Platform/openbas/pull/1789)
