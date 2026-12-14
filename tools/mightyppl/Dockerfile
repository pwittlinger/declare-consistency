# MightyPPL (MITL with past -> timed automata, finite-word emptiness check) for declare-consistency.
#
#   docker build -t declare-consistency/mightyppl tools/mightyppl
#   java -jar target/declare-consistency.jar ... --backend both \
#        --mightyppl-cmd "docker run --rm -i declare-consistency/mightyppl {stdin}"
FROM ubuntu:24.04

RUN apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends \
      g++ make git curl ca-certificates perl tar cmake libboost-dev default-jre-headless \
    && rm -rf /var/lib/apt/lists/*

COPY build-mightyppl.sh mitppl-stdin.sh /opt/mightyppl/
RUN sed -i 's/\r$//' /opt/mightyppl/*.sh \
    && MITL_HOME=/opt/mitl BOOST_ROOT=/usr bash /opt/mightyppl/build-mightyppl.sh \
    && ln -s /opt/mitl/MightyPPL/build/mitppl /usr/local/bin/mitppl \
    && install -m 755 /opt/mightyppl/mitppl-stdin.sh /usr/local/bin/mitppl-stdin

ENTRYPOINT ["mitppl-stdin"]
