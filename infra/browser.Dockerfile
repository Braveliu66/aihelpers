FROM mcr.microsoft.com/playwright/python:v1.56.0-noble
RUN pip install --no-cache-dir playwright==1.56.0
WORKDIR /opt/worker
ENV PROFILE_ROOT=/home/pwuser/profiles PYTHONUNBUFFERED=1
RUN install -d -m 0700 -o pwuser -g pwuser /home/pwuser/profiles
COPY walk.py test_browser.py test_walk.py /opt/worker/
USER pwuser
ENTRYPOINT ["python", "walk.py"]
