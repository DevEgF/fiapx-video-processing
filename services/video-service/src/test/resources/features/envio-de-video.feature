# language: pt
Funcionalidade: Envio de vídeo
  Para ter os frames do meu vídeo
  Como usuário autenticado
  Quero enviar o vídeo e acompanhá-lo na listagem

  Cenário: Usuário autenticado envia um vídeo e ele aparece na listagem como QUEUED
    Dado um usuário autenticado
    Quando ele envia o vídeo "aula-01.mp4"
    Então a resposta tem o status 202
    E o vídeo enviado está em estado "QUEUED"
    E a listagem do usuário mostra o vídeo "aula-01.mp4" como "QUEUED"

  Cenário: Usuário sem token não envia
    Dado um usuário sem token
    Quando ele envia o vídeo "aula-01.mp4"
    Então a resposta tem o status 401
    E a resposta é o erro "UNAUTHORIZED"
