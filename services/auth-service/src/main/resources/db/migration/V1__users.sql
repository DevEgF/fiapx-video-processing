-- Usuários do auth-service (banco auth). O e-mail chega normalizado (sem espaços nas pontas e em
-- minúsculas); a restrição de minúsculas garante no banco que a unicidade ignora a caixa.
CREATE TABLE users (
    id            UUID         PRIMARY KEY,
    name          VARCHAR(120) NOT NULL,
    email         VARCHAR(254) NOT NULL,
    password_hash VARCHAR(100) NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT ck_users_email_lowercase CHECK (email = lower(email))
);
