# RabbitMQ oficial + correções de segurança do Alpine que a imagem ainda não trouxe (o scan do CI barra HIGH/CRITICAL que
# já têm correção — ex.: busybox 1.37.0-r30 → r31 e OpenSSL 3.5.9 → 3.5.10, dezembro de 2026). Mesmo padrão do Redis.
# Quando a imagem oficial trouxer a correção, o apk upgrade vira um passo vazio. O broker e o rabbitmq-init usam esta.
FROM rabbitmq:4.4-alpine@sha256:c71e1fed771e837b535e8dc6f54f09b6048190b71e85003d02afc07e6542f0df
RUN apk upgrade --no-cache
