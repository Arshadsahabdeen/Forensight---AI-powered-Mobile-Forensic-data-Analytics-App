FROM python:3.12-slim
WORKDIR /app
ENV PYTHONDONTWRITEBYTECODE=1 PYTHONUNBUFFERED=1
COPY requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt
COPY app ./app
RUN python -c "from app.services.semantic import prepare_model; prepare_model()" && chmod -R a+rX /app/models
ENV HF_HUB_OFFLINE=1
RUN useradd --system --uid 10002 forensight && install -d -o forensight /app/state
USER forensight
EXPOSE 8000
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8000"]
