-- Executado pela imagem do PostgreSQL só na primeira inicialização do volume.
-- Os valores de acesso dos três usuários chegam pelas variáveis de ambiente do pod
-- (Secret postgres-credentials) e são lidos com \getenv: nada fica escrito neste arquivo.
\getenv auth_value AUTH_DB_PASSWORD
\getenv video_value VIDEO_DB_PASSWORD
\getenv notification_value NOTIFICATION_DB_PASSWORD

SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', role_name, role_value)
FROM (VALUES ('auth', :'auth_value'), ('video', :'video_value'), ('notification', :'notification_value'))
  AS roles(role_name, role_value)
\gexec

CREATE DATABASE auth OWNER auth;
CREATE DATABASE video OWNER video;
CREATE DATABASE notification OWNER notification;

-- Cada usuário só entra no seu banco.
REVOKE ALL ON DATABASE auth FROM PUBLIC;
REVOKE ALL ON DATABASE video FROM PUBLIC;
REVOKE ALL ON DATABASE notification FROM PUBLIC;
