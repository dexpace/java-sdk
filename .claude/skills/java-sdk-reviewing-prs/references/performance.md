# Performance

The angle that asks what each piece of new work costs in time and memory, what it grows with, and
whether a correct alternative costs less. `sdk-benchmarks`' allocation gate counts only the
per-call allocation of the scenarios it names, so any other cost read off the code is a
`question:` until a probe counts it, and a count is derived as `java-sdk-verifying-changes` says.

1. Name each loop, copy, buffer, allocation and blocking wait the change adds to a request's path,
   the input dimension it grows with and its worst shape; its limit is Robustness's.
2. Count its work at n, 2n and 4n on that shape, on both trees, with a probe counting what it does
   (calls, bytes copied, objects allocated), never wall-clock time alone; grow each dimension a
   nested loop iterates on its own.
3. Price the path every request takes, a plugin or hook every pipeline runs or a header every request
   carries, against the path a body or a page adds.
4. Read each body the change reads whole where streaming suffices, each copy of a buffer per chunk,
   and each collection that keeps its peak after it is cleared.
5. Hold each cost the change states or weighs to a run on an input where it can occur.

A finding gives the gap measured on both trees and the correct alternative closing it. The matrix
is each new piece of work with its growth, bound and measured cost.
