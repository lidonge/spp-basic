import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonStreamContext;
import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.SerializationConfig;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.ser.BeanPropertyWriter;
import com.fasterxml.jackson.databind.ser.BeanSerializerModifier;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.springframework.context.annotation.Bean;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Generated only when a model of the project lies on a reference cycle of its participant facts.
 * While a scenario runs, {@code a.peer = b; b.peer = a} is allowed. A reply cuts the cycle where it
 * closes, as on the native target: written depth first, a fact whose value is an object already on
 * the current output path is left out (an element or map value that is such an object is left out
 * of its collection); an object reached twice on different paths is written in full both times.
 * The cut is a serializer change for the generated models from which a cycle can be reached
 * ({@link Checked}), registered with the application's JSON mapper; no other class changes. A
 * stored participant is a tree, and cutting would lose facts: one that refers back to an object on
 * its own path is refused with {@code PARTICIPANT_REFERENCE_CYCLE} (status 500) inside the
 * transaction, through the generated walk of each such model.
 */
@RestControllerAdvice
public class SppReferenceCycles {
  public static final String CODE = "PARTICIPANT_REFERENCE_CYCLE";

  /** The refusal of a stored participant; never a business rejection. */
  public static final class Refused extends IllegalStateException {
    public Refused() {
      super(CODE);
    }
  }

  /**
   * A generated model from which a reference cycle can be reached: walks its facts that can reach
   * one.
   */
  public interface Checked {
    void sppAcyclic(Set<Object> path);
  }

  /**
   * A generated reply record that lists the facts of one participant: the cut treats it as that
   * participant on the output path.
   */
  public interface StandsFor {
    Object sppStandsFor();
  }

  /** The reply cut, added to the application's JSON mapper. */
  @Bean
  public static Module sppReferenceCycleCut() {
    return new SimpleModule("spp-reference-cycle-cut").setSerializerModifier(new Cut());
  }

  /**
   * The envelope routes ({@code /api/...}) answer {@code {"error": code}}, resource routes a
   * problem detail.
   */
  @ExceptionHandler(Refused.class)
  public ResponseEntity<Object> refused(HttpServletRequest request) {
    if (request.getRequestURI().startsWith("/api/"))
      return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("error", CODE));
    var problem = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, CODE);
    problem.setTitle("Participant not stored");
    problem.setProperty("code", CODE);
    return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(problem);
  }

  /**
   * Throws {@link Refused} when a value (a model, or a list or array of them) refers back along one
   * path.
   */
  public static void requireAcyclic(Object... values) {
    for (Object value : values) walk(value, null);
  }

  /**
   * The value as a JSON tree, written with the given objects (the participant, then each object down to the
   * value's owner; null entries are skipped) on the output path, so a fact that refers back to one of them is cut as in
   * the whole reply. Null when the value is one of those objects: the key is not written.
   */
  public static com.fasterxml.jackson.databind.JsonNode tree(
      com.fasterxml.jackson.databind.ObjectMapper json, Object value, Object... above) {
    Object[] path = Arrays.stream(above).filter(item -> item != null).toArray();
    value = belowAncestors(value, path);
    if (value == null) return null;
    try {
      var buffer = new com.fasterxml.jackson.databind.util.TokenBuffer(json, false);
      for (Object item : path) {
        buffer.writeStartObject(item);
        buffer.writeFieldName("f");
      }
      json.writeValue(buffer, value);
      for (int index = 0; index < path.length; index++) buffer.writeEndObject();
      com.fasterxml.jackson.databind.JsonNode node = json.readTree(buffer.asParser());
      for (int index = 0; index < path.length; index++) node = node.get("f");
      return node;
    } catch (java.io.IOException failure) {
      throw new IllegalStateException(failure);
    }
  }

  /** Walks one value on the current path; a new path for each model reached from the top. */
  public static void walk(Object value, Set<Object> path) {
    if (value instanceof Checked model) {
      model.sppAcyclic(path == null ? Collections.newSetFromMap(new IdentityHashMap<>()) : path);
    } else if (value instanceof Collection<?> items) {
      for (Object item : items) walk(item, path);
    } else if (value instanceof Object[] items) {
      for (Object item : items) walk(item, path);
    }
  }

  private static final class Cut extends BeanSerializerModifier {
    @Override
    public List<BeanPropertyWriter> changeProperties(
        SerializationConfig config, BeanDescription description, List<BeanPropertyWriter> properties) {
      Class<?> type = description.getBeanClass();
      if (!Checked.class.isAssignableFrom(type) && !StandsFor.class.isAssignableFrom(type))
        return properties;
      var cut = new ArrayList<BeanPropertyWriter>(properties.size());
      // Only a plain writer is wrapped: a virtual property (@JsonAppend) or any other writer is left as built.
      for (var property : properties)
        cut.add(property.getClass() == BeanPropertyWriter.class ? new CutProperty(property) : property);
      return cut;
    }
  }

  private static final class CutProperty extends BeanPropertyWriter {
    CutProperty(BeanPropertyWriter base) {
      super(base);
    }

    @Override
    public void serializeAsField(Object bean, JsonGenerator generator, SerializerProvider provider)
        throws Exception {
      Object value = get(bean);
      if (value != null) {
        if (onPath(generator, value)) return;
        Object kept = withoutAncestors(item -> onPath(generator, item), value);
        if (kept != value) {
          generator.writeFieldName(_name);
          provider.defaultSerializeValue(kept, generator);
          return;
        }
      }
      super.serializeAsField(bean, generator, provider);
    }
  }

  private static boolean onPath(JsonGenerator generator, Object value) {
    for (JsonStreamContext context = generator.getOutputContext();
        context != null;
        context = context.getParent()) {
      Object written = context.getCurrentValue();
      if (written == value || written instanceof StandsFor record && record.sppStandsFor() == value)
        return true;
    }
    return false;
  }

  /**
   * The collection, map or array without the elements that are on the output path, at every depth (a
   * list of lists, a map whose values are lists); the value itself when nothing is left out.
   */
  private static Object withoutAncestors(Predicate<Object> onPath, Object value) {
    if (value instanceof Collection<?> items) {
      var kept = new ArrayList<Object>(items.size());
      boolean changed = false;
      for (Object item : items) {
        Object now = item == null ? null : onPath.test(item) ? DROPPED : withoutAncestors(onPath, item);
        if (now != item) changed = true;
        if (now != DROPPED) kept.add(now);
      }
      return changed ? kept : value;
    }
    if (value instanceof Map<?, ?> map) {
      var kept = new LinkedHashMap<Object, Object>();
      boolean changed = false;
      for (var entry : map.entrySet()) {
        Object item = entry.getValue();
        Object now = item == null ? null : onPath.test(item) ? DROPPED : withoutAncestors(onPath, item);
        if (now != item) changed = true;
        if (now != DROPPED) kept.put(entry.getKey(), now);
      }
      return changed ? kept : value;
    }
    if (value instanceof Object[] items) {
      var kept = new ArrayList<Object>(items.length);
      boolean changed = false;
      for (Object item : items) {
        Object now = item == null ? null : onPath.test(item) ? DROPPED : withoutAncestors(onPath, item);
        if (now != item) changed = true;
        if (now != DROPPED) kept.add(now);
      }
      return changed ? kept.toArray(length -> Arrays.copyOf(items, length)) : value;
    }
    return value;
  }

  /**
   * A fact written below the given objects (a participant and the objects down to the fact's owner): null when
   * the fact is one of those objects (it is left out), else the fact without the elements that are one of them, at
   * every depth.
   */
  private static Object belowAncestors(Object fact, Object[] ancestors) {
    Predicate<Object> on =
        item -> {
          for (Object ancestor : ancestors) if (ancestor == item) return true;
          return false;
        };
    return on.test(fact) ? null : withoutAncestors(on, fact);
  }

  private static final Object DROPPED = new Object();
}
