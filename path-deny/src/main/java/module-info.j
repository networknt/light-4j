module com.networknt.path.deny {
    exports com.networknt.pathdeny;

    requires com.networknt.config;
    requires com.networknt.handler;
    requires com.networknt.server;
    requires undertow.core;
    requires org.slf4j;
}
