# Courseware-pipeline

## Demo data

Start the backend with the `demo` Spring profile to seed three fictional courses,
their modules and lessons, and tagged materials with downloadable sample PDFs:

```bash
cd backend/unicloud
DB_HOST=localhost \
DB_PORT=5432 \
STORAGE_ROOT_DIR="$HOME/.local/share/unicloud/storage" \
SPRING_CONFIG_IMPORT=optional:file:./.env[.properties] \
SPRING_PROFILES_ACTIVE=demo \
./mvnw spring-boot:run
```

The optional config import loads `backend/unicloud/.env` when launching from the
backend directory. The host and port overrides are for running Maven on the host
against a local PostgreSQL instance; change them if your database is elsewhere.
The storage path is persistent and writable for a local user. The seeder creates
the `teacher1` demo identity when it does not exist. Repeated starts skip courses
already seeded by their demo course codes. Enable this profile only for a demo
environment; it is not active by default.
