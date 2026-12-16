ARG POSTGRES_VERSION=17
FROM postgres:${POSTGRES_VERSION}

RUN apt-get update \
    && apt-get install -y --no-install-recommends patroni python3-etcd curl \
    && rm -rf /var/lib/apt/lists/*

COPY patroni.yml /etc/patroni/patroni.yml
COPY post_init.sh /etc/patroni/post_init.sh

RUN sed -i 's/\r$//' /etc/patroni/post_init.sh /etc/patroni/patroni.yml \
    && chmod +x /etc/patroni/post_init.sh \
    && mkdir -p /var/lib/postgresql/data \
    && chown -R postgres:postgres /etc/patroni /var/lib/postgresql/data \
    && chmod 0700 /var/lib/postgresql/data

USER postgres
CMD ["patroni", "/etc/patroni/patroni.yml"]