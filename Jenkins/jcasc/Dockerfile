ARG JENKINS_TAG=lts-alpine-jdk25
FROM jenkins/jenkins:${JENKINS_TAG}

# Устанавливаем плагины из списка
COPY --chown=jenkins:jenkins plugins.txt /usr/share/jenkins/ref/plugins.txt
RUN jenkins-plugin-cli --plugin-file /usr/share/jenkins/ref/plugins.txt

# Определяем конфигурацию JCasC (вне JENKINS_HOME, чтобы volume ее не перекрывал)
COPY --chown=jenkins:jenkins jenkins.yaml /usr/share/jenkins/casc/jenkins.yaml
ENV CASC_JENKINS_CONFIG=/usr/share/jenkins/casc/jenkins.yaml

# Отключает мастер первоначальной настройки
ENV JAVA_OPTS="-Djenkins.install.runSetupWizard=false"