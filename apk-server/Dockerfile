FROM python:3.12-slim
WORKDIR /app
COPY server.py store.py axml.py admin.html ./
ENV APK_DATA=/data APK_PORT=8080
VOLUME /data
EXPOSE 8080
CMD ["python", "server.py"]
