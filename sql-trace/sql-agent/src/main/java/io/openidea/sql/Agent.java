package io.openidea.sql;

import io.openidea.sql.bridge.Bridge;
import net.bytebuddy.agent.builder.AgentBuilder;
import net.bytebuddy.asm.Advice;
import net.bytebuddy.implementation.bytecode.assign.Assigner;

import java.io.InputStream;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.jar.JarFile;

import static net.bytebuddy.matcher.ElementMatchers.*;

public final class Agent {
    private static JarFile bridgeJar;
    private static SessionServer server;

    private Agent() { }

    public static synchronized void premain(String args, Instrumentation instrumentation) {
        if (server != null) return;
        try {
            Path bridge = Files.createTempFile("openidea-sql-bridge-", ".jar");
            bridge.toFile().deleteOnExit();
            try (InputStream resource = Agent.class.getResourceAsStream("/bootstrap-bridge.jar")) {
                if (resource == null) throw new IllegalStateException("bootstrap bridge missing");
                Files.copy(resource, bridge, StandardCopyOption.REPLACE_EXISTING);
            }
            bridgeJar = new JarFile(bridge.toFile());
            instrumentation.appendToBootstrapClassLoaderSearch(bridgeJar);
            install(instrumentation);
            server = new SessionServer();
            server.startAndPublish();
            System.err.println("SQL_TRACE_AGENT_READY protocol=1");
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                SessionServer current = server;
                if (current != null) current.shutdown();
            }, "sql-trace-shutdown"));
        } catch (Exception e) {
            System.err.println("SQL_TRACE_AGENT_INIT_FAILED type=" + e.getClass().getSimpleName());
            if (server != null) {
                server.shutdown();
                server = null;
            }
        }
    }

    private static void install(Instrumentation instrumentation) {
        new AgentBuilder.Default()
            .disableClassFormatChanges()
            .assureReadEdgeTo(instrumentation, Bridge.class)
            .with(AgentBuilder.RedefinitionStrategy.RETRANSFORMATION)
            .with(new AgentBuilder.Listener.Adapter() {
                @Override public void onError(String typeName, ClassLoader loader, net.bytebuddy.utility.JavaModule module, boolean loaded, Throwable error) {
                    System.err.println("SQL_TRACE_TRANSFORM_FAILED class=" + typeName + " type=" + error.getClass().getSimpleName());
                }
            })
            .type(
                nameStartsWith("com.mysql.cj.jdbc.")
                    .or(nameStartsWith("com.mysql.jdbc."))
                    .or(nameStartsWith("org.postgresql.jdbc."))
                    .and(not(isInterface()))
                    .and(hasSuperType(named("java.sql.Connection")).or(hasSuperType(named("java.sql.Statement"))))
            )
            .transform((builder, type, loader, module, domain) -> builder
                .visit(Advice.to(ConnectionAdvice.class).on(isConstructor()))
                .visit(Advice.to(PrepareAdvice.class).on(isPublic().and(not(isAbstract())).and(named("prepareStatement").or(named("prepareCall")).or(named("createStatement")))))
                .visit(Advice.to(ParameterAdvice.class).on(isPublic().and(not(isAbstract())).and(nameMatches("set(Null|Boolean|Byte|Short|Int|Long|Float|Double|BigDecimal|String|Bytes|Date|Time|Timestamp|Object|AsciiStream|UnicodeStream|BinaryStream|CharacterStream|Blob|Clob|NClob|NString|NCharacterStream|Array|Ref|URL|SQLXML)"))))
                .visit(Advice.to(ExecuteAdvice.class).on(isPublic().and(not(isAbstract())).and(nameMatches("execute(Query|Update|LargeUpdate|Batch|LargeBatch)?"))))
                .visit(Advice.to(AddBatchAdvice.class).on(isPublic().and(not(isAbstract())).and(named("addBatch"))))
                .visit(Advice.to(ClearAdvice.class).on(isPublic().and(not(isAbstract())).and(named("clearParameters").or(named("clearBatch")).or(named("close")))))
            )
            .installOn(instrumentation);
    }

    public static class PrepareAdvice {
        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.This Object connection,
                                @Advice.Argument(value = 0, optional = true, typing = Assigner.Typing.DYNAMIC) Object sql,
                                @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object result,
                                @Advice.Origin("#t") String origin,
                                @Advice.Origin("#m") String method,
                                @Advice.Thrown Throwable error) {
            if (error == null) Bridge.prepared(connection, result, sql, origin, method.equals("prepareCall"));
        }
    }

    public static class ConnectionAdvice {
        @Advice.OnMethodExit(suppress = Throwable.class)
        public static void exit(@Advice.This Object connection, @Advice.Origin("#t") String origin) {
            if (connection instanceof java.sql.Connection && connection.getClass().getName().equals(origin))
                Bridge.connected(connection, origin);
        }
    }

    public static class ParameterAdvice {
        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.This Object statement, @Advice.Origin("#m") String method,
                                @Advice.AllArguments Object[] args, @Advice.Thrown Throwable error) {
            if (error == null) Bridge.parameter(statement, method, args);
        }
    }

    public static class ExecuteAdvice {
        @Advice.OnMethodEnter(suppress = Throwable.class)
        public static Object enter(@Advice.This Object statement, @Advice.Origin("#m") String method,
                                   @Advice.AllArguments Object[] args) {
            return Bridge.begin(statement, method, args);
        }
        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.Enter Object context,
                                @Advice.Return(typing = Assigner.Typing.DYNAMIC) Object result,
                                @Advice.Thrown Throwable error) {
            Bridge.end(context, result, error);
        }
    }

    public static class AddBatchAdvice {
        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.This Object statement,
                                @Advice.Argument(value = 0, optional = true, typing = Assigner.Typing.DYNAMIC) Object sql,
                                @Advice.Thrown Throwable error) {
            if (error == null) Bridge.addBatch(statement, sql);
        }
    }

    public static class ClearAdvice {
        @Advice.OnMethodExit(onThrowable = Throwable.class, suppress = Throwable.class)
        public static void exit(@Advice.This Object statement, @Advice.Origin("#m") String method,
                                @Advice.Thrown Throwable error) {
            if (error != null) return;
            if (method.equals("clearParameters")) Bridge.clearParameters(statement);
            if (method.equals("clearBatch")) Bridge.clearBatch(statement);
            if (method.equals("close")) Bridge.closed(statement);
        }
    }
}
