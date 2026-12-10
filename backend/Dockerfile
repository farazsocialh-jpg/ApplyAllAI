FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

# Typst is not packaged in Debian bookworm; install the pinned static binary.
# Noto Sans + CJK + Arabic + emoji cover every bundled ATS template.
ARG TYPST_VERSION=0.12.0
RUN apt-get update && apt-get upgrade -y --no-install-recommends \
    && apt-get install -y --no-install-recommends \
    ca-certificates \
    curl \
    xz-utils \
    fonts-noto \
    fonts-noto-cjk \
    fonts-noto-color-emoji \
    fonts-liberation \
    && curl -fsSL \
        "https://github.com/typst/typst/releases/download/v${TYPST_VERSION}/typst-x86_64-unknown-linux-musl.tar.xz" \
        -o /tmp/typst.tar.xz \
    && tar -xJf /tmp/typst.tar.xz -C /tmp \
    && install -m 0755 /tmp/typst-x86_64-unknown-linux-musl/typst /usr/local/bin/typst \
    && rm -rf /tmp/typst.tar.xz /tmp/typst-x86_64-unknown-linux-musl /var/lib/apt/lists/*

WORKDIR /app
COPY pyproject.toml ./
# Render Free has 512 MB RAM; fastembed/onnxruntime do not fit, so the image
# installs only the production extra.  ranking.py falls back to hashed vectors.
RUN pip install --no-cache-dir --break-system-packages ".[prod]" \
    && rm -rf /root/.cache/pip

# Cache the httpfs extension in /app/.duckdb_extensions, the directory
# job_search.py prefers.  /tmp can be shadowed by an empty runtime mount.
RUN mkdir -p /app/.duckdb_extensions \
    && python3 -c "import duckdb; c = duckdb.connect(); c.execute(\"SET extension_directory='/app/.duckdb_extensions'; INSTALL httpfs;")"

COPY app/ ./app/
EXPOSE 8000

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
