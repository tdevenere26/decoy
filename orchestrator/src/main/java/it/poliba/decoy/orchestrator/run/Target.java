package it.poliba.decoy.orchestrator.run;

/** "host:porta" spezzato in host e porta. Il formato è già garantito dallo schema delle catene. */
record Target(String host, int port) {

    static Target parse(String hostPort) {
        int colon = hostPort.lastIndexOf(':');
        return new Target(hostPort.substring(0, colon), Integer.parseInt(hostPort.substring(colon + 1)));
    }
}
