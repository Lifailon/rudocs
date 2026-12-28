ARG JENKINS_AGENT_TAG=latest-jdk25
FROM jenkins/inbound-agent:${JENKINS_AGENT_TAG}

ARG GO_VERSION=

USER root

# Установка дополнительных пакетов
RUN apt-get update && apt-get install -y \
    git \
    curl \
    iputils-ping \
    netcat-openbsd \
    make \
    tmux \
    jq \
    python3-pip

# Ansible
RUN pip3 install --break-system-packages ansible

# Go
RUN ARCH="$(dpkg --print-architecture)" && \
    VERSION="${GO_VERSION:-$(curl -sSLf 'https://go.dev/VERSION?m=text' | head -1)}" && \
    curl -sSLf "https://go.dev/dl/${VERSION}.linux-${ARCH}.tar.gz" -o /tmp/go.tar.gz && \
    tar -xzf /tmp/go.tar.gz -C /usr/local && \
    rm /tmp/go.tar.gz

# Добавляем Go в PATH
ENV PATH="/usr/local/go/bin:${PATH}"

USER jenkins

# Проверка версий
RUN java -version && \
    python3 --version && \
    ansible --version && \
    go version && \
    git version && \
    jq --version

# Переменные для запуска передаются через environment (.env файл) при запуске в docker compose
# /opt/java/openjdk/bin/java -jar /usr/share/jenkins/agent.jar -secret $JENKINS_SECRET -name $JENKINS_AGENT_NAME -url $JENKINS_URL
ENTRYPOINT ["/usr/local/bin/jenkins-agent"]