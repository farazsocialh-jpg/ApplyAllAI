# Minimal API image. Heavy ML/docling/GLiNER engines are intentionally NOT
# installed here; they are opt-in extras mounted/used by separate workers.
FROM python:3.12-slim

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1

WORKDIR /app
COPY pyproject.toml ./
RUN pip install --no-cache-dir --break-system-packages . \
    && rm -rf /root/.cache/pip

COPY app/ ./app/
EXPOSE 8000

CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
