# SPDX-License-Identifier: GPL-3.0-or-later
# Copyright (C) 2026 Kex Agent AI Contributors
# Image vLLM enrichie du plugin Looped Qwen3.8-27B (`vllm-looped-qwen38`, zero fork vLLM).
# Pré-requis hôte : GPU NVIDIA CUDA (>= 48 Go VRAM en FP8 ou >= 80 Go VRAM en BF16).
ARG VLLM_BASE_IMAGE=vllm/vllm-openai:latest
FROM ${VLLM_BASE_IMAGE}

RUN apt-get update && apt-get install -y --no-install-recommends git && rm -rf /var/lib/apt/lists/* \
 && pip install --no-cache-dir "git+https://github.com/jasontitus/loopedqwen.git#subdirectory=vllm_looped_qwen38"
