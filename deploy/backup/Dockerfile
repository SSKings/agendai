# Cópia de segurança do banco (ADR-019): o pg_dump da mesma versão do servidor + age (cifra com a chave PÚBLICA; a
# privada nunca fica no servidor). Mesma imagem do banco, fixada por digest; apk upgrade como as outras. Sem o gosu
# da imagem oficial (binário Go que o scan barra e que aqui não serve: o container já roda sem root).
FROM postgres:16-alpine@sha256:f2f98726820d0342055351c6e9d36e705f5bfffb3dd53ff556325114b08afb6d
RUN apk upgrade --no-cache \
 && apk add --no-cache age \
 && rm -f /usr/local/bin/gosu \
 && mkdir -p /backups && chown postgres:postgres /backups && chmod 700 /backups
COPY --chmod=755 backup.sh /usr/local/bin/backup.sh
USER postgres
WORKDIR /backups
ENTRYPOINT ["/usr/local/bin/backup.sh"]
CMD ["loop"]
