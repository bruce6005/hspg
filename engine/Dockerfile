# Build from the repository root: docker build -f engine/Dockerfile .
#
# The simulator is compiled from source at a pinned commit, so no binary lives in this
# repository. To move to another version, change AUTOTAVERN_REPO / AUTOTAVERN_REF.
# Current pin: MCG-NJU/AutoTavern pull request 5 (Battlegrounds 37.2.2).
ARG AUTOTAVERN_REPO=https://github.com/MCG-NJU/AutoTavern.git
ARG AUTOTAVERN_REF=4dcbdc8c93095b99086e219501f8620e3c644076

FROM python:3.12-slim AS build
ARG AUTOTAVERN_REPO
ARG AUTOTAVERN_REF
RUN apt-get update && apt-get install -y --no-install-recommends git curl ca-certificates build-essential \
    && rm -rf /var/lib/apt/lists/*
RUN curl -sSf https://sh.rustup.rs | sh -s -- -y --profile minimal
ENV PATH="/root/.cargo/bin:${PATH}"
RUN pip install --no-cache-dir maturin
WORKDIR /src
RUN git init -q . && git fetch -q --depth 1 "${AUTOTAVERN_REPO}" "${AUTOTAVERN_REF}" && git checkout -q FETCH_HEAD
# Our addition: Game.seat_state(), which writes what a bot is sent straight from Rust. No rule changes.
COPY engine/patches /patches
RUN git apply --verbose /patches/*.patch
RUN maturin build --release --out /dist

# docker build -f engine/Dockerfile --target wheel -o wheels .   copies the wheel out
FROM scratch AS wheel
COPY --from=build /dist/ /

FROM python:3.12-slim
WORKDIR /srv
COPY engine/requirements.txt .
RUN --mount=type=bind,from=build,source=/dist,target=/dist \
    pip install --no-cache-dir -r requirements.txt /dist/taverngym-*.whl
COPY engine/app app
COPY engine/tests tests

RUN useradd --system arena
USER arena
EXPOSE 8090
# One worker: live games are kept in this process's memory.
CMD ["uvicorn", "app.main:app", "--host", "0.0.0.0", "--port", "8090", "--workers", "1"]
