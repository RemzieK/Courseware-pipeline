-- Registers an H2 ALIAS for pg_trgm's similarity() so SearchSpecification
-- (built for PostgreSQL) can run against the in-memory test database.
CREATE ALIAS IF NOT EXISTS similarity FOR "bg.tu.unicloud.testsupport.H2SimilarityFunction.similarity";
