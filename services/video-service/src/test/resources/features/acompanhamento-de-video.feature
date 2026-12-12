# language: pt
Funcionalidade: Acompanhamento de vídeo
  Para saber o que aconteceu com o meu vídeo
  Como usuário autenticado
  Quero ver o status mudar quando o processamento termina e baixar o resultado

  Cenário: Quando o processamento conclui, o status vira COMPLETED e o download devolve o zip
    Dado um usuário autenticado que enviou o vídeo "aula-01.mp4"
    E o resultado do processamento está guardado no armazenamento
    Quando o worker publica o início e a conclusão do processamento com 3 quadros
    Então o status do vídeo passa a ser "COMPLETED"
    E a consulta do vídeo mostra 3 quadros
    E o download devolve o zip do resultado com o nome "aula-01_frames.zip"

  Cenário: Quando o processamento falha, o status vira FAILED com o motivo
    Dado um usuário autenticado que enviou o vídeo "falso.mp4"
    Quando o worker publica a falha do processamento com o motivo "O arquivo enviado não é um vídeo válido ou está corrompido."
    Então o status do vídeo passa a ser "FAILED"
    E a consulta do vídeo mostra o motivo "O arquivo enviado não é um vídeo válido ou está corrompido."
    E o download responde 409 com o erro "VIDEO_NOT_READY"
