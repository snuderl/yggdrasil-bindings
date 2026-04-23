package io.getunleash.engine;

import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;

/**
 * Steady-state hot-path benchmark. Run with the {@code gc} profiler (configured in build.gradle.kts
 * or passed via {@code -Pjmh.profilers=gc}) to see {@code gc.alloc.rate.norm} (bytes allocated per
 * invocation). That figure is the primary signal that the buffer-pool / boxing optimisations are
 * having the intended effect — it should drop noticeably versus a baseline without pooling.
 */
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@State(Scope.Benchmark)
public class IsEnabledBenchmark {

  private UnleashEngine engine;
  private Context minimalContext;
  private Context contextWithProperties;

  @Setup(Level.Trial)
  public void setUp() throws Exception {
    engine = new UnleashEngine();
    String json = new String(Files.readAllBytes(Paths.get("../test-data/simple.json")));
    engine.takeState(json);

    minimalContext = new Context();
    minimalContext.setUserId("user123");
    minimalContext.setSessionId("session456");
    minimalContext.setAppName("benchmark");

    contextWithProperties = new Context();
    contextWithProperties.setUserId("user123");
    contextWithProperties.setSessionId("session456");
    contextWithProperties.setAppName("benchmark");
    Map<String, String> props = new LinkedHashMap<>();
    props.put("tier", "gold");
    props.put("country", "NO");
    props.put("beta", "true");
    props.put("region", "eu-west-1");
    contextWithProperties.setProperties(props);
  }

  @Benchmark
  public FlatResponse<Boolean> isEnabled_minimalContext() throws Exception {
    return engine.isEnabled("Feature.A", minimalContext);
  }

  @Benchmark
  public FlatResponse<Boolean> isEnabled_contextWithProperties() throws Exception {
    return engine.isEnabled("Feature.A", contextWithProperties);
  }

  @Benchmark
  public FlatResponse<VariantDef> getVariant_minimalContext() throws Exception {
    return engine.getVariant("Feature.A", minimalContext);
  }
}
