# Jarvis personal browser Python backend / cloud sandbox image.
FROM python:3.12-slim

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1 \
    JARVIS_BROWSER_DB=/data/jarvis_browser.db

WORKDIR /app

COPY backend/requirements.txt /app/requirements.txt
RUN pip install --no-cache-dir -r /app/requirements.txt

COPY backend/app.py /app/app.py
RUN useradd --create-home --uid 10001 jarvis && mkdir -p /data && chown jarvis:jarvis /data
USER jarvis

EXPOSE 8080
CMD ["uvicorn", "app:app", "--host", "0.0.0.0", "--port", "8080"]
