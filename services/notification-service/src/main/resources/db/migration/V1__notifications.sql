-- Notificações do notification-service (banco notification).
--
-- Só existem linhas de e-mails ENVIADOS: a linha é gravada na mesma transação do envio e desfeita se o envio falha.
-- UNIQUE (video_id, type) é a trava de "um e-mail por vídeo": o mesmo evento entregue duas vezes, ou vindo do worker e do
-- video-service, encontra a linha e não envia de novo.
CREATE TABLE notifications (
    id        UUID         PRIMARY KEY,
    video_id  UUID         NOT NULL,
    type      VARCHAR(30)  NOT NULL,
    recipient VARCHAR(254) NOT NULL,
    status    VARCHAR(10)  NOT NULL,
    sent_at   TIMESTAMPTZ  NOT NULL,
    CONSTRAINT uk_notifications_video_type UNIQUE (video_id, type),
    CONSTRAINT ck_notifications_type CHECK (type IN ('PROCESSING_FAILED')),
    CONSTRAINT ck_notifications_status CHECK (status = 'SENT')
);
