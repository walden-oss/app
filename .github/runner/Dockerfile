FROM ghcr.io/actions/actions-runner:2.338.2@sha256:6d0b2d80d80f143f77dcb676e50920100bbb547e39e883454d57f45ab8c31300

USER root
RUN apt-get update && apt-get install -y --no-install-recommends \
    build-essential dpkg-dev gawk libexpat1-dev libxkbcommon0 patch patchelf \
    python3 wayland-protocols xkb-data xz-utils && rm -rf /var/lib/apt/lists/* \
    && install -d -o runner -g runner -m 0700 /runner-state
COPY --chmod=755 entrypoint.sh /usr/local/bin/walden-runner

USER runner
WORKDIR /runner-state
ENTRYPOINT ["/usr/local/bin/walden-runner"]
