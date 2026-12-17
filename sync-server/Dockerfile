FROM python:3.12-alpine

RUN adduser -D -u 10001 cinelite && mkdir -p /data && chown cinelite /data
WORKDIR /app
COPY server.py /app/server.py

ENV SYNC_DATA=/data \
    SYNC_HOST=0.0.0.0 \
    SYNC_PORT=8787 \
    PYTHONUNBUFFERED=1

USER cinelite
VOLUME ["/data"]
EXPOSE 8787
HEALTHCHECK --interval=60s --timeout=5s CMD wget -qO- http://127.0.0.1:8787/health || exit 1
CMD ["python", "/app/server.py"]
