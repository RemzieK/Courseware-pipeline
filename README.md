# Courseware-pipeline

## Demo data

Start MinIO and PostgreSQL, then start the backend with the `demo` Spring profile
to seed three fictional courses, their modules and lessons, and tagged materials
with downloadable sample PDFs:

```bash
docker compose up -d db minio
cd backend/unicloud
DB_HOST=localhost \
DB_PORT=5432 \
STORAGE_PROVIDER=s3 \
STORAGE_S3_ENDPOINT=http://localhost:9000 \
STORAGE_S3_PUBLIC_ENDPOINT=http://localhost:9000 \
STORAGE_S3_ACCESS_KEY=minioadmin \
STORAGE_S3_SECRET_KEY=minioadmin \
STORAGE_S3_CREATE_BUCKET_IF_MISSING=true \
SPRING_CONFIG_IMPORT=optional:file:./.env[.properties] \
SPRING_PROFILES_ACTIVE=demo \
./mvnw spring-boot:run
```

The optional config import loads `backend/unicloud/.env` when launching from the
backend directory. The host and port overrides are for running Maven on the host
against a local PostgreSQL instance; change them if your database is elsewhere.
MinIO stores the uploaded objects in the `minio_data` volume; the backend does not
persist uploaded files on its own disk. The defaults above are for local
development only. The seeder creates the `teacher1` demo identity when it does not
exist. Repeated starts skip courses already seeded by their demo course codes.
Enable this profile only for a demo environment; it is not active by default.

### MinIO Community Edition image

MinIO no longer publishes prebuilt Community Edition container images to Docker
Hub. Build the pinned upstream release locally once (requires Git, Go, and Docker):

```bash
git clone https://github.com/minio/minio.git /tmp/minio-uc65
cd /tmp/minio-uc65
git checkout RELEASE.2025-10-15T17-29-55Z
TAG=minio/minio:RELEASE.2025-10-15T17-29-55Z make docker
```

The local tag above is used by both Docker Compose and the storage integration
test. Run the focused test from the backend directory with:

```bash
./mvnw -Dtest=S3StorageServiceIntegrationTest test
```

To use a different local MinIO-compatible image, set `UC65_MINIO_IMAGE` to its
image name and tag before running the test.
