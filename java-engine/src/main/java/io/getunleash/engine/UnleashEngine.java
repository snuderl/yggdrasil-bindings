package io.getunleash.engine;

import com.google.flatbuffers.FlatBufferBuilder;
import io.getunleash.yggdrasil.messaging.*;
import java.lang.ref.Cleaner;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.*;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class UnleashEngine {
  private static final Logger LOGGER = LoggerFactory.getLogger(UnleashEngine.class);
  private static final Cleaner CLEANER = Cleaner.create();

  private static final int BUILDER_INITIAL_CAPACITY = 1024;
  private static final int BUILDER_POOL_MAX = 64;
  private static final FlatBufferBuilderPool BUILDER_POOL =
      new FlatBufferBuilderPool(BUILDER_INITIAL_CAPACITY, BUILDER_POOL_MAX);
  private static final int[] EMPTY_OFFSETS = new int[0];
  private static final String RUNTIME_HOSTNAME = resolveRuntimeHostname();

  private final NativeInterface nativeEngine;
  private final CustomStrategiesEvaluator customStrategiesEvaluator;

  /*
   * Default constructor for UnleashEngine. Used when no custom strategies are needed.
   */
  public UnleashEngine() {
    this(new FlatInterface(), null, null);
  }

  /*
   * Constructor for UnleashEngine with custom strategies.
   *
   * @param customStrategies List of custom strategies to be used.
   */
  public UnleashEngine(List<IStrategy> customStrategies) {
    this(new FlatInterface(), customStrategies, null);
  }

  /*
   * Constructor for UnleashEngine with custom strategies and a fallback strategy.
   *
   * @param customStrategies List of custom strategies to be used.
   * @param fallbackStrategy Fallback strategy to be used when no other strategy matches.
   */
  public UnleashEngine(List<IStrategy> customStrategies, IStrategy fallbackStrategy) {
    this(new FlatInterface(), customStrategies, fallbackStrategy);
  }

  // Only visible for testing
  UnleashEngine(
      NativeInterface nativeInterface,
      List<IStrategy> customStrategies,
      IStrategy fallbackStrategy) {
    this.nativeEngine = nativeInterface;
    if (customStrategies != null && !customStrategies.isEmpty()) {
      List<String> builtInStrategies = getBuiltInStrategies();
      this.customStrategiesEvaluator =
          new CustomStrategiesEvaluator(
              customStrategies.stream(), fallbackStrategy, new HashSet<>(builtInStrategies));
    } else {
      this.customStrategiesEvaluator =
          new CustomStrategiesEvaluator(Stream.empty(), fallbackStrategy, new HashSet<>());
    }

    CLEANER.register(this, nativeEngine::freeEngine);
  }

  private static String resolveRuntimeHostname() {
    String hostname = System.getProperty("hostname");
    if (hostname == null) {
      try {
        hostname = InetAddress.getLocalHost().getHostName();
      } catch (UnknownHostException e) {
        hostname = "undefined";
      }
    }
    return hostname;
  }

  private static int[] buildProperties(FlatBufferBuilder builder, Map<String, String> properties) {
    if (properties == null || properties.isEmpty()) {
      return EMPTY_OFFSETS;
    }
    int[] offsets = new int[properties.size()];
    int count = 0;
    for (Map.Entry<String, String> entry : properties.entrySet()) {
      if (entry.getValue() == null) {
        continue;
      }
      int keyOffset = builder.createString(entry.getKey());
      int valueOffset = builder.createString(entry.getValue());
      offsets[count++] = PropertyEntry.createPropertyEntry(builder, keyOffset, valueOffset);
    }
    if (count == offsets.length) {
      return offsets;
    }
    if (count == 0) {
      return EMPTY_OFFSETS;
    }
    int[] trimmed = new int[count];
    System.arraycopy(offsets, 0, trimmed, 0, count);
    return trimmed;
  }

  private static int[] buildCustomStrategyResults(
      FlatBufferBuilder builder, Map<String, Boolean> results) {
    if (results == null || results.isEmpty()) {
      return EMPTY_OFFSETS;
    }
    int[] offsets = new int[results.size()];
    int count = 0;
    for (Map.Entry<String, Boolean> entry : results.entrySet()) {
      Boolean value = entry.getValue();
      if (value == null) {
        continue;
      }
      int keyOffset = builder.createString(entry.getKey());
      offsets[count++] =
          PropertyEntry.createPropertyEntry(builder, keyOffset, value ? 1 : 0);
    }
    if (count == offsets.length) {
      return offsets;
    }
    if (count == 0) {
      return EMPTY_OFFSETS;
    }
    int[] trimmed = new int[count];
    System.arraycopy(offsets, 0, trimmed, 0, count);
    return trimmed;
  }

  /**
   * Builds the FlatBuffer context message into the provided (pooled) {@link FlatBufferBuilder}
   * and returns a {@link ByteBuffer} view of the finished message, ready to be handed straight to
   * the native engine. The returned buffer aliases the builder's internal direct buffer — the
   * builder must not be released back to the pool until the native call has returned.
   */
  private static ByteBuffer buildMessage(
      FlatBufferBuilder builder,
      String toggleName,
      Context context,
      Map<String, Boolean> customStrategyResults) {
    int toggleNameOffset = builder.createString(toggleName);

    if (context != null) {
      int userIdOffset =
          context.getUserId() != null ? builder.createString(context.getUserId()) : 0;

      int sessionIdOffset =
          context.getSessionId() != null ? builder.createString(context.getSessionId()) : 0;

      int appNameOffset =
          context.getAppName() != null ? builder.createString(context.getAppName()) : 0;

      int remoteAddressOffset =
          context.getRemoteAddress() != null ? builder.createString(context.getRemoteAddress()) : 0;

      String currentTime =
          context.getCurrentTime() != null
              ? context.getCurrentTime()
              : Instant.now().toString();
      int currentTimeOffset = builder.createString(currentTime);

      int environmentOffset =
          context.getEnvironment() != null ? builder.createString(context.getEnvironment()) : 0;

      int[] propertyOffsets = buildProperties(builder, context.getProperties());
      int[] customStrategyResultsOffsets =
          buildCustomStrategyResults(builder, customStrategyResults);

      int runtimeHostnameOffset = builder.createString(RUNTIME_HOSTNAME);

      int propsVec =
          propertyOffsets.length > 0
              ? ContextMessage.createPropertiesVector(builder, propertyOffsets)
              : 0;
      int customStrategyResultsVec =
          customStrategyResultsOffsets.length > 0
              ? ContextMessage.createCustomStrategiesResultsVector(
                  builder, customStrategyResultsOffsets)
              : 0;

      ContextMessage.startContextMessage(builder);

      if (userIdOffset != 0) ContextMessage.addUserId(builder, userIdOffset);
      if (sessionIdOffset != 0) ContextMessage.addSessionId(builder, sessionIdOffset);
      if (appNameOffset != 0) ContextMessage.addAppName(builder, appNameOffset);
      if (environmentOffset != 0) ContextMessage.addEnvironment(builder, environmentOffset);
      if (remoteAddressOffset != 0) ContextMessage.addRemoteAddress(builder, remoteAddressOffset);
      ContextMessage.addRuntimeHostname(builder, runtimeHostnameOffset);

      ContextMessage.addCurrentTime(builder, currentTimeOffset);
      if (propsVec != 0) {
        ContextMessage.addProperties(builder, propsVec);
      }
      if (customStrategyResultsVec != 0) {
        ContextMessage.addCustomStrategiesResults(builder, customStrategyResultsVec);
      }
    }
    ContextMessage.addToggleName(builder, toggleNameOffset);

    int ctx = ContextMessage.endContextMessage(builder);
    builder.finish(ctx);

    // The native FFI (see jni_bridge.rs) reads from `GetDirectBufferAddress(ctx)`, i.e. the
    // buffer's base address, for `len` bytes. FlatBufferBuilder writes backwards, so the finished
    // message sits at `[position()..limit())` instead of `[0..len)`. compact() memmoves it to
    // offset 0 (in-place, no allocation), and flip() sets position=0, limit=len so that the
    // builder's own buffer can be handed straight to JNI.
    ByteBuffer data = builder.dataBuffer();
    data.compact();
    data.flip();
    return data;
  }

  public void takeState(String clientFeatures) throws YggdrasilInvalidInputException {
    if (clientFeatures == null) {
      return;
    }
    try {
      TakeStateResponse takeStateResponse = this.nativeEngine.takeState(clientFeatures);
      customStrategiesEvaluator.loadStrategiesFor(takeStateResponse);
    } catch (RuntimeException e) {
      throw new YggdrasilInvalidInputException("Failed to take state:", e);
    }
  }

  /**
   * Used to evaluate a feature toggle.
   *
   * @param toggleName The name of the feature toggle to evaluate.
   * @param context The context in which to evaluate the feature toggle.
   * @return A response containing the evaluation result and impression data.
   * @throws YggdrasilInvalidInputException If there is an error evaluating the feature toggle.
   */
  public FlatResponse<Boolean> isEnabled(String toggleName, Context context)
      throws YggdrasilInvalidInputException {
    if (toggleName == null) {
      return new FlatResponse<>(false, false);
    }
    Map<String, Boolean> strategyResults = customStrategiesEvaluator.eval(toggleName, context);
    FlatBufferBuilder builder = BUILDER_POOL.acquire();
    try {
      ByteBuffer contextBytes = buildMessage(builder, toggleName, context, strategyResults);
      Response response = this.nativeEngine.checkEnabled(contextBytes);

      if (response.error() != null) {
        String error = response.error();
        throw new YggdrasilInvalidInputException(error);
      }

      if (response.hasEnabled()) {
        return new FlatResponse<>(response.impressionData(), response.enabled());
      } else {
        return new FlatResponse<>(response.impressionData(), null);
      }
    } catch (RuntimeException e) {
      LOGGER.warn("Could not check if toggle is enabled: {}", e.getMessage(), e);
      return new FlatResponse<>(false, null);
    } finally {
      BUILDER_POOL.release(builder);
    }
  }

  /**
   * Used to get the active variant for a toggle and the current context.
   *
   * @param toggleName The name of the toggle to check.
   * @param context The context to use for the toggle check.
   * @return A FlatResponse containing the impression data and the active variant.
   * @throws YggdrasilInvalidInputException If the input is invalid.
   */
  public FlatResponse<VariantDef> getVariant(String toggleName, Context context)
      throws YggdrasilInvalidInputException {
    Map<String, Boolean> strategyResults = customStrategiesEvaluator.eval(toggleName, context);
    FlatBufferBuilder builder = BUILDER_POOL.acquire();
    try {
      ByteBuffer contextBytes = buildMessage(builder, toggleName, context, strategyResults);
      Variant variant = this.nativeEngine.checkVariant(contextBytes);
      if (variant.name() != null) {
        Payload payload = null;

        VariantPayload variantPayload = variant.payload();

        if (variantPayload != null) {
          payload = new Payload();
          payload.setType(variant.payload().payloadType());
          payload.setValue(variant.payload().value());
        }

        if (variant.error() != null) {
          String error = variant.error();
          throw new YggdrasilInvalidInputException(error);
        }

        return new FlatResponse<>(
            variant.impressionData(),
            new VariantDef(variant.name(), payload, variant.enabled(), variant.featureEnabled()));
      } else {
        return new FlatResponse<>(false, null);
      }
    } catch (RuntimeException e) {
      LOGGER.warn("Could not get variant for toggle '{}': {}", toggleName, e.getMessage(), e);
      return new FlatResponse<>(false, null);
    } finally {
      BUILDER_POOL.release(builder);
    }
  }

  /**
   * Returns a list of built-in strategies that Yggdrasil supports.
   *
   * @return A list of built-in strategies.
   */
  public List<String> getBuiltInStrategies() {
    BuiltInStrategies builtInStrategies = FlatInterface.getBuiltInStrategies();
    if (builtInStrategies != null) {
      List<String> builtInStrategiesNames = new ArrayList<>(builtInStrategies.valuesLength());
      for (int i = 0; i < builtInStrategies.valuesLength(); i++) {
        builtInStrategiesNames.add(builtInStrategies.values(i));
      }
      return builtInStrategiesNames;
    } else {
      return Collections.emptyList();
    }
  }

  /**
   * Which version of Yggdrasil is being used.
   *
   * @return The version string.
   */
  public static String getCoreVersion() {
    return NativeBridge.getCoreVersion();
  }

  public String getState() {
    return this.nativeEngine.getState();
  }

  /**
   * Get all toggles that is loaded in the engine.
   *
   * @return A list of FeatureDef objects representing the loaded toggles.
   */
  public List<io.getunleash.engine.FeatureDef> listKnownToggles() {
    try {
      var knownToggles = this.nativeEngine.listKnownToggles();
      var toggleList = new ArrayList<FeatureDef>(knownToggles.itemsLength());
      for (int i = 0; i < knownToggles.itemsLength(); i++) {
        var tempFeature = knownToggles.items(i);
        toggleList.add(
            new FeatureDef(
                tempFeature.name(),
                tempFeature.type(),
                tempFeature.project(),
                tempFeature.enabled()));
      }
      return toggleList;
    } catch (RuntimeException e) {
      LOGGER.warn("Could not list known toggles: {}", e.getMessage(), e);
      return Collections.emptyList();
    }
  }

  /**
   * Get the metrics for the engine. Metrics are collected during evaluation of feature toggles as
   * well as when getVariant is called.
   *
   * @return A MetricsBucket object representing the engine's metrics.
   */
  public MetricsBucket getMetrics() {
    var metrics = this.nativeEngine.getMetrics();
    Map<String, FeatureCount> toggles = new HashMap<>();
    for (int i = 0; i < metrics.togglesLength(); i++) {
      ToggleEntry toggleEntry = metrics.toggles(i);
      ToggleStats stats = toggleEntry.value();

      Map<String, Long> variants = new HashMap<>();
      for (int j = 0; j < stats.variantsLength(); j++) {
        VariantEntry variant = stats.variants(j);
        variants.put(variant.key(), variant.value());
      }
      FeatureCount featureCount = new FeatureCount(stats.yes(), stats.no(), variants);

      toggles.put(toggleEntry.key(), featureCount);
    }
    return new MetricsBucket(
        Instant.ofEpochMilli(metrics.start()), Instant.ofEpochMilli(metrics.stop()), toggles);
  }

  // Only visible for testing.
  Map<String, Boolean> customStrategiesEvaluatorEval(String featureName, Context context) {
    return this.customStrategiesEvaluator.eval(featureName, context);
  }
}
