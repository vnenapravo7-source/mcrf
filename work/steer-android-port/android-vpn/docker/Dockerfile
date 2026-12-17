FROM esl-android-build:latest
USER root
SHELL ["/bin/bash", "-ec"]
RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
    build-essential ca-certificates cmake curl git ninja-build patch python3 unzip xz-utils
RUN sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:?missing Android SDK}}" && \
    manager="$(command -v sdkmanager || echo "$sdk/cmdline-tools/latest/bin/sdkmanager")" && \
    yes | "$manager" --sdk_root="$sdk" --licenses >/dev/null && \
    "$manager" --sdk_root="$sdk" 'ndk;27.2.12479018' 'cmake;3.22.1' 'platforms;android-34' 'build-tools;36.0.0'
# Match gradle/wrapper/gradle-wrapper.properties. Use the existing JDK 17.
RUN curl -fsSL --retry 3 https://services.gradle.org/distributions/gradle-9.1.0-bin.zip -o /tmp/gradle.zip && \
    echo 'a17ddd85a26b6a7f5ddb71ff8b05fc5104c0202c6e64782429790c933686c806  /tmp/gradle.zip' | sha256sum -c - && \
    unzip -q /tmp/gradle.zip -d /opt && unlink /tmp/gradle.zip
ENV PATH="/opt/gradle-9.1.0/bin:${PATH}"
WORKDIR /port/android-vpn
ENTRYPOINT ["bash", "docker/build.sh"]
