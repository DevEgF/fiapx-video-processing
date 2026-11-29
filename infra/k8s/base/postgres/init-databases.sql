-- Executado pela imagem do PostgreSQL só na primeira inicialização do volume.
-- As senhas chegam pelas variáveis de ambiente do pod (Secret postgres-credentials)
-- e são lidas com \getenv: nenhuma senha fica escrita neste arquivo.
\getenv auth_pw AUTH_DB_PASSWORD
\getenv video_pw VIDEO_DB_PASSWORD
\getenv notification_pw NOTIFICATION_DB_PASSWORD

CREATE ROLE auth LOGIN PASSWORD :'auth_pw';
CREATE ROLE video LOGIN PASSWORD :'video_pw';
CREATE ROLE notification LOGIN PASSWORD :'notification_pw';

CREATE DATABASE auth OWNER auth;
CREATE DATABASE video OWNER video;
CREATE DATABASE notification OWNER notification;

-- Cada usuário só entra no seu banco.
REVOKE ALL ON DATABASE auth FROM PUBLIC;
REVOKE ALL ON DATABASE video FROM PUBLIC;
REVOKE ALL ON DATABASE notification FROM PUBLIC;
