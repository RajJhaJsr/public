FROM python:3.12-slim
ARG SERVICE
WORKDIR /app
ENV HF_HUB_OFFLINE=1 TRANSFORMERS_OFFLINE=1 PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements-${SERVICE}.txt /tmp/requirements.txt
RUN pip install --no-cache-dir -r /tmp/requirements.txt && useradd --uid 10001 --no-create-home copilot
COPY ${SERVICE}.py /app/service.py
USER 10001:10001
EXPOSE 8000
CMD ["uvicorn","service:app","--host","0.0.0.0","--port","8000","--workers","1","--limit-concurrency","4","--timeout-keep-alive","5"]
