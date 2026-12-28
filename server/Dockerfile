# Nomi account + cloud sync + admin console server (Python 3.12 stdlib only)
# Build from the repository root:
#   docker build -f server/Dockerfile -t nomi-server .
FROM python:3.12-slim

WORKDIR /app
COPY server/ /app/server/

ENV PYTHONUNBUFFERED=1 \
    NOMI_HOST=0.0.0.0 \
    NOMI_PORT=8787 \
    NOMI_DB=/data/nomi.db

RUN mkdir -p /data && useradd --system --uid 10001 --create-home nomi && chown -R nomi:nomi /data /app
USER nomi
VOLUME ["/data"]
EXPOSE 8787

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD python -c "import os,urllib.request; urllib.request.urlopen('http://127.0.0.1:'+os.environ.get('NOMI_PORT','8787')+'/api/v1/health', timeout=3)" || exit 1

CMD ["python", "server/nomi_server.py"]
