# syntax=docker/dockerfile:1.7
FROM python:3.11-slim AS llama
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates cmake g++ make && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:7befec5f2a7fbd7fc69b69e4f80c9824a64cb760cd1b18aa0e1a6b1af53de7d8 https://codeload.github.com/ggml-org/llama.cpp/tar.gz/2d8a32502909ca065c41c4cf5f2fb1c427c047fc /tmp/llama.tar.gz
RUN mkdir /opt/llama && tar -xzf /tmp/llama.tar.gz -C /opt/llama --strip-components=1
COPY native /build
RUN cmake -S /build -B /build/out -DCMAKE_BUILD_TYPE=Release && cmake --build /build/out --target verify-adapter -j 3

FROM python:3.11-slim
ENV PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 PIP_DISABLE_PIP_VERSION_CHECK=1 TOKENIZERS_PARALLELISM=false
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates libgomp1 libstdc++6 && rm -rf /var/lib/apt/lists/*
RUN python -m pip install --no-cache-dir torch==2.8.0 --index-url https://download.pytorch.org/whl/cpu
COPY requirements.txt /tmp/tuner-requirements.txt
RUN python -m pip install --no-cache-dir -r /tmp/tuner-requirements.txt
COPY --from=llama /build/out/verify-adapter /usr/local/bin/verify-adapter
COPY --from=llama /opt/llama/convert_lora_to_gguf.py /opt/llama/convert_lora_to_gguf.py
COPY --from=llama /opt/llama/conversion /opt/llama/conversion
COPY --from=llama /opt/llama/gguf-py /opt/llama/gguf-py
RUN groupadd -g 10001 tuner && useradd -M -u 10001 -g tuner tuner
WORKDIR /app
COPY *.py /app/
COPY templates /app/templates
COPY static /app/static
USER tuner
EXPOSE 8790
CMD ["gunicorn", "--bind", "0.0.0.0:8790", "--workers", "1", "--threads", "4", "web:create_app()"]
