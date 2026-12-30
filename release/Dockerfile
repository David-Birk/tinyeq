# Baut den Daemon gegen Debian 13. Läuft damit dort und auf allem Neueren (Arch, Fedora, …).
FROM rust:1-trixie
RUN apt-get update && apt-get install -y --no-install-recommends clang libclang-dev libpipewire-0.3-dev pkg-config \
    && rm -rf /var/lib/apt/lists/*
WORKDIR /src
