FROM python:3.12-slim

WORKDIR /app

ENV PYTHONDONTWRITEBYTECODE=1 \
    PYTHONUNBUFFERED=1

COPY requirements.txt ./
RUN pip install --no-cache-dir -r requirements.txt

COPY watcher.py ./

# 설정/키 파일(호스트 소유, 600 권한)을 읽어야 하므로 root 로 실행. 열린 포트 없음.
ENTRYPOINT ["python", "watcher.py", "--stay-alive"]
