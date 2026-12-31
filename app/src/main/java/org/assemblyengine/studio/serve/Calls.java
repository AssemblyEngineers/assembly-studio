package org.assemblyengine.studio.serve;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.ObjLongConsumer;
import org.assemblyengine.studio.contracts.ContractSchema;
import org.assemblyengine.studio.lsp.ServeRefusal;
import org.assemblyengine.studio.lsp.UnreadReply;
import org.jspecify.annotations.Nullable;

/// The request path every namespace client shares: send, type a refusal, check the reply against
/// its schema, and only then build a model from it.
final class Calls {
  private Calls() {}

  /// Sends a request and reads the reply as `parse` does, once `schema` accepts it.
  ///
  /// The future fails with a [ServeError] for a refusal, a [MalformedReply] for a reply that breaks
  /// the contract, an [UnreadReply] where checking or reading it throws an `Error`, and otherwise
  /// with what the connection failed with, such as a timeout.
  static <T> CompletableFuture<T> request(
      ServeChannel channel,
      String method,
      @Nullable Map<String, Object> params,
      ContractSchema schema,
      @Nullable String definition,
      Function<Object, T> parse) {
    return request(
        channel,
        method,
        params,
        schema,
        definition,
        parse,
        (result, bad) -> new MalformedReply(method, bad));
  }

  static <T> CompletableFuture<T> request(
      ServeChannel channel,
      String method,
      @Nullable Map<String, Object> params,
      ContractSchema schema,
      @Nullable String definition,
      Function<Object, T> parse,
      BiFunction<Object, RuntimeException, MalformedReply> malformed) {
    Function<Object, T> read =
        UnreadReply.reading(
            method,
            result -> {
              try {
                if (definition == null) schema.validate(result);
                else schema.validate(result, definition);
                return parse.apply(result);
              } catch (RuntimeException bad) {
                throw new CompletionException(malformed.apply(result, bad));
              }
            });
    var wire = channel.request(method, params);
    var reply =
        wire.handle((result, failure) -> {
          if (failure != null) throw new CompletionException(typed(failure));
          return read.apply(result);
        });
    reply.whenComplete((result, error) -> {
      if (reply.isCancelled()) wire.cancel(false);
    });
    return reply;
  }

  /// Sends a request whose reply is null.
  static CompletableFuture<Void> requestNothing(
      ServeChannel channel, String method, Map<String, Object> params) {
    return channel
        .request(method, params)
        .handle((result, failure) -> {
          if (failure != null) throw new CompletionException(typed(failure));
          if (result != null)
            throw new CompletionException(
                new MalformedReply(method, new IllegalArgumentException("The result is not null")));
          return null;
        });
  }

  /// Listens for a notification, checks each against `schema` and passes a model of it on. A
  /// notification that breaks the contract goes to `malformed` instead and the listener stays.
  static <T> Runnable subscribe(
      ServeChannel channel,
      String method,
      ContractSchema schema,
      String definition,
      Function<Object, T> parse,
      Consumer<T> listener,
      Consumer<MalformedReply> malformed) {
    return subscribe(
        channel,
        method,
        schema,
        definition,
        parse,
        (T model, long generation) -> listener.accept(model),
        malformed);
  }

  /// As above, also giving the listener the generation of the connection it was read from.
  static <T> Runnable subscribe(
      ServeChannel channel,
      String method,
      ContractSchema schema,
      String definition,
      Function<Object, T> parse,
      ObjLongConsumer<T> listener,
      Consumer<MalformedReply> malformed) {
    return channel.subscribeWithGeneration(
        method,
        (params, generation) -> {
          T model;
          try {
            schema.validate(params, definition);
            model = parse.apply(params);
          } catch (RuntimeException bad) {
            malformed.accept(new MalformedReply(method, bad));
            return;
          }
          listener.accept(model, generation);
        });
  }

  private static Throwable typed(Throwable failure) {
    while (failure instanceof CompletionException && failure.getCause() != null)
      failure = failure.getCause();
    return failure instanceof ServeRefusal refusal ? ServeError.of(refusal) : failure;
  }
}
