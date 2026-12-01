#!/usr/bin/env bash
set -euo pipefail

case "${1:-run}" in
    register)
        if [[ -e .runner ]]; then
            echo 'The runner is already registered.' >&2
            exit 1
        fi
        if [[ ! -x ./config.sh ]]; then
            cp -a /home/runner/. .
        fi
        IFS= read -r ACTIONS_RUNNER_INPUT_TOKEN
        : "${ACTIONS_RUNNER_INPUT_TOKEN:?Missing runner registration token on stdin}"
        export ACTIONS_RUNNER_INPUT_TOKEN
        exec ./config.sh --unattended --url https://github.com/walden-oss/app \
            --name walden-hk --labels walden-hk --work _work
        ;;
    run)
        if [[ ! -s .runner || ! -s .credentials ]]; then
            echo 'Register this runner before starting it.' >&2
            exit 1
        fi
        exec ./run.sh
        ;;
    *)
        echo 'Expected register or run.' >&2
        exit 2
        ;;
esac
