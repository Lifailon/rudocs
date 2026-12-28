ARG JENKINS_SERVER_TAG=alpine-jdk25
FROM jenkins/jenkins:${JENKINS_SERVER_TAG}

# Устанавливаем плагины из списка
COPY --chown=jenkins:jenkins server/plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt

# Отключает мастер первоначальной настройки для настройки из конфигурации JCasC
ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false"