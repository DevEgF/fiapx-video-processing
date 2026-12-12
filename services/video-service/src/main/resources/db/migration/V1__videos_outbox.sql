-- Vídeos e outbox do video-service (banco video).
--
-- videos: um vídeo por envio aceito. O nome original (original_filename) é só dado de exibição; a chave
-- do objeto (storage_key) é uploads/{id}/source.{ext} e nunca o contém. zip_key, frame_count e
-- error_message ficam nulos até o processamento terminar.
CREATE TABLE videos (
    id                UUID         PRIMARY KEY,
    user_id           UUID         NOT NULL,
    user_email        VARCHAR(254) NOT NULL,
    original_filename VARCHAR(255) NOT NULL,
    size_bytes        BIGINT       NOT NULL,
    storage_key       VARCHAR(400) NOT NULL,
    status            VARCHAR(20)  NOT NULL,
    zip_key           VARCHAR(400),
    frame_count       INT,
    error_message     VARCHAR(500),
    created_at        TIMESTAMPTZ  NOT NULL,
    updated_at        TIMESTAMPTZ  NOT NULL,
    CONSTRAINT ck_videos_status CHECK (status IN ('QUEUED', 'PROCESSING', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_videos_size CHECK (size_bytes > 0)
);

-- A listagem do usuário: só os dele, do mais novo para o mais antigo.
CREATE INDEX ix_videos_user_created ON videos (user_id, created_at DESC);

-- outbox: o evento é gravado na mesma transação do vídeo e só depois levado ao RabbitMQ. published_at
-- nulo significa pendente; o índice parcial mantém a busca das pendentes barata.
CREATE TABLE outbox (
    id           UUID         PRIMARY KEY,
    routing_key  VARCHAR(100) NOT NULL,
    payload      JSONB        NOT NULL,
    created_at   TIMESTAMPTZ  NOT NULL,
    published_at TIMESTAMPTZ
);

CREATE INDEX ix_outbox_pending ON outbox (created_at) WHERE published_at IS NULL;
