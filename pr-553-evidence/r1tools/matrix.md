**3a. Consumers inside sdk-core main (columns = consuming package)**

| mechanism | client | http.context | http.pipeline | http.pipeline.steps | http.response | http.response.exception | instrumentation | operation | pagination | pipeline | pipeline.step | pipeline.step.retry | util | total |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stage-pipeline-sync | · | · | 3 | 13 | · | · | · | · | · | · | · | · | · | 16 |
| async-pipeline | · | · | · | 5 | · | · | · | · | · | · | · | · | · | 5 |
| async-steps | · | · | 1 | · | · | · | · | · | · | · | · | · | · | 1 |
| recovery-layer | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| context-chain | · | · | · | · | · | · | · | 1 | · | 3 | 4 | · | · | 8 |
| transport-spi-sync | 1 | · | 3 | · | · | · | · | · | 1 | 1 | · | 1 | · | 7 |
| transport-spi-async+bridges | · | · | 3 | · | · | · | · | · | 1 | · | · | · | · | 4 |
| retry-math | · | · | · | 4 | · | 1 | · | · | · | · | · | 1 | · | 6 |
| retry-steps(sync) | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 2 |
| redirect | · | · | 1 | 2 | · | · | · | · | · | · | · | · | · | 3 |
| auth-steps(sync) | · | · | · | 1 | · | · | · | · | · | · | · | · | · | 1 |
| auth-package | · | · | · | 3 | · | · | · | · | · | · | · | · | 1 | 4 |
| instrumentation-steps(sync) | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 2 |
| metrics | · | · | · | 2 | · | · | · | · | · | · | · | · | · | 2 |
| tracing(Tracer,Span,HttpTracer*) | · | 4 | · | 3 | · | · | · | · | · | · | · | · | · | 7 |
| date/throw steps(sync) | · | · | 1 | · | · | · | · | · | · | · | · | · | · | 1 |
| pagination | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| sse | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| mdc(MdcSnapshot) | · | · | · | 1 | · | · | · | · | · | · | · | · | · | 1 |
| RequestOptions | 2 | · | 7 | 1 | · | · | · | · | 2 | · | · | · | · | 12 |
| OperationParams | · | · | · | · | · | · | · | 1 | · | · | · | · | · | 1 |
| Futures/interruptibleFuture | 1 | · | 4 | 3 | · | · | · | · | 1 | · | · | · | · | 9 |
| Clock | · | · | · | 8 | · | · | · | · | · | · | · | · | · | 8 |
| Closeables | · | · | · | · | · | · | · | · | · | · | · | · | 1 | 1 |
| UrlRedactor | · | · | · | 4 | · | · | 1 | · | · | · | · | · | · | 5 |
| Loggable*Body | · | · | · | 3 | · | · | · | · | · | · | · | · | · | 3 |
| HttpExceptionFactory | · | · | · | · | 1 | · | · | · | · | · | 1 | 1 | · | 3 |

**3b. Consumers in tests and other modules (columns = module:source set)**

| mechanism | core-test | core-testFixtures | a-coroutines:main | a-coroutines:test | a-netty:main | a-netty:test | a-reactor:main | a-reactor:test | a-virtualthreads:main | a-virtualthreads:test | example:main | io-okio3:test | shrink-test:main | t-jdkhttp:main | t-jdkhttp:test | t-okhttp:main | t-okhttp:test | total |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stage-pipeline-sync | 17 | · | · | · | · | · | · | · | · | · | 2 | · | · | · | · | · | · | 19 |
| async-pipeline | 7 | · | 1 | 1 | 1 | 1 | 1 | 1 | · | · | · | · | · | · | · | · | · | 13 |
| async-steps | 5 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 5 |
| recovery-layer | 6 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| context-chain | 9 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 9 |
| transport-spi-sync | 13 | 1 | 1 | 1 | · | · | · | · | 1 | 1 | 1 | · | 1 | 1 | · | 1 | · | 22 |
| transport-spi-async+bridges | 12 | · | 1 | 1 | 1 | 1 | 1 | 1 | 1 | 1 | · | · | · | 1 | · | 1 | · | 22 |
| retry-math | 7 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 7 |
| retry-steps(sync) | 8 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 9 |
| redirect | 6 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 7 |
| auth-steps(sync) | 2 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 3 |
| auth-package | 21 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | 1 | · | 1 | 24 |
| instrumentation-steps(sync) | 7 | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | · | 8 |
| metrics | 6 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| tracing(Tracer,Span,HttpTracer*) | 13 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 13 |
| date/throw steps(sync) | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |
| pagination | 16 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 16 |
| sse | 6 | · | · | · | · | · | 1 | 1 | · | · | · | · | · | · | · | · | · | 8 |
| mdc(MdcSnapshot) | 1 | · | · | · | 1 | · | 1 | · | 1 | · | · | · | · | · | · | · | · | 4 |
| RequestOptions | 8 | · | 1 | 1 | 1 | · | 1 | · | 1 | 1 | · | · | · | 1 | 1 | 1 | 1 | 18 |
| OperationParams | 1 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 1 |
| Futures/interruptibleFuture | 6 | · | · | · | 1 | · | · | · | · | · | · | · | · | 1 | · | · | · | 8 |
| Clock | 5 | 1 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 6 |
| Closeables | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 0 |
| UrlRedactor | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |
| Loggable*Body | 5 | · | · | · | · | · | · | · | · | · | · | 1 | · | · | · | · | · | 6 |
| HttpExceptionFactory | 2 | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | · | 2 |

