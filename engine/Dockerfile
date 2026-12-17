# Build from the repository root: docker build -f engine/Dockerfile .
FROM python:3.12-slim

WORKDIR /srv
COPY wheels/ /tmp/wheels/
COPY engine/requirements.txt .
RUN pip install --no-cache-dir -r requirements.txt /tmp/wheels/taverngym-*manylinux*.whl && rm -rf /tmp/wheels
COPY engine/app app

RUN useradd --system arena
USER arena
EXPOSE 8090
# One worker: live games are kept in this process's memory.
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8090", "--workers", "1"]
