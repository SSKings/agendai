# RabbitMQ oficial + correções de segurança do Alpine que a imagem ainda não trouxe (o scan do CI barra HIGH/CRITICAL que
# já têm correção — ex.: busybox 1.37.0-r30 → r31 e OpenSSL 3.5.9 → 3.5.10, dezembro de 2026). Mesmo padrão do Redis.
# Quando a imagem oficial trouxer a correção, o apk upgrade vira um passo vazio. O broker e o rabbitmq-init usam esta.
FROM rabbitmq:4.1-alpine@sha256:146b4c1ceed64aa5ac1931f5bf1aac1b10ad0ac8193773410e0c1d15050f8ec7
RUN apk upgrade --no-cache
