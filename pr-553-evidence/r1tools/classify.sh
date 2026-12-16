# prints: class \t relpath   (D=deleted, P=ported to a plugin then file removed, R=rewritten in place, S=other)
C=sdk-core/src/main/kotlin/org/dexpace/sdk/core
for f in $(git ls-files "$C/*.kt"); do
  r=${f#$C/}
  case "$r" in
    http/pipeline/HttpPipeline.kt|http/pipeline/HttpPipelineBuilder.kt) c=P;;
    http/pipeline/steps/Async*|http/pipeline/steps/DefaultAsync*|http/pipeline/steps/AuthStep.kt|http/pipeline/steps/RedirectStep.kt|http/pipeline/steps/RetryStep.kt|http/pipeline/steps/InstrumentationStep.kt|http/pipeline/steps/CrossOriginRedirectMarker.kt) c=D;;
    http/pipeline/steps/*) c=P;;
    http/pipeline/*) c=D;;
    http/context/*|pipeline/*|client/AsyncHttpClient.kt) c=D;;
    client/HttpClient.kt|http/request/RequestOptions.kt|operation/OperationParams.kt|pagination/Paginator.kt|pagination/AsyncPaginator.kt|pagination/PageWalker.kt|http/sse/ServerSentEventReader.kt|instrumentation/MdcSnapshot.kt|auth/BearerTokenProvider.kt) c=R;;
    *) c=S;;
  esac
  printf '%s\t%s\n' "$c" "$f"
done
