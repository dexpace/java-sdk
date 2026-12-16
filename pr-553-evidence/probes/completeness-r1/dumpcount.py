import re, sys, os, glob
root='/home/user/java-sdk/sdk-core/src/main/kotlin/org/dexpace/sdk/core/'
deleted = [f'http/pipeline/{n}.kt' for n in ['Stage','StagedSteps','HttpStep','PipelineNext','PipelineCallState']]
deleted += [os.path.relpath(p, root) for p in glob.glob(root+'http/pipeline/Async*.kt')]
deleted += [f'http/pipeline/steps/{n}.kt' for n in ['AuthStep','RedirectStep','RetryStep','InstrumentationStep','AsyncAuthStep','AsyncRetryStep','AsyncBearerTokenAuthStep','AsyncThrowOnHttpErrorStep','DefaultAsyncInstrumentationStep','DefaultAsyncRetryStep','CrossOriginRedirectMarker']]
deleted += ['client/AsyncHttpClient.kt']
deleted += [os.path.relpath(p, root) for p in glob.glob(root+'http/context/*.kt')]
deleted += [os.path.relpath(p, root) for p in glob.glob(root+'pipeline/**/*.kt', recursive=True)]
ported = ['http/pipeline/HttpPipeline.kt','http/pipeline/HttpPipelineBuilder.kt'] + [os.path.relpath(p, root) for p in glob.glob(root+'http/pipeline/steps/*.kt') if os.path.relpath(p,root) not in deleted]
def names(files):
    out=set()
    for f in files:
        src=open(root+f).read()
        pkg=re.search(r'^package ([\w.]+)', src, re.M).group(1).replace('.','/')
        for m in re.finditer(r'^(?:public |internal |private )?(?:sealed |abstract |open |data |final |fun )*(?:class|interface|object|enum class|annotation class) (\w+)', src, re.M):
            out.add(pkg+'/'+m.group(1))
        jn=re.search(r'@file:JvmName\("(\w+)"\)', src)
        out.add(pkg+'/'+(jn.group(1) if jn else os.path.basename(f)[:-3]+'Kt'))
    return out
api=open('/home/user/java-sdk/sdk-core/api/sdk-core.api').read().split('\n')
def count(cls):
    types=members=0; cur=False
    for l in api:
        m=re.match(r"^(public|protected) [^{]*?\bclass (\S+)", l)
        if m:
            fq=m.group(2); outer=fq.split('$')[0]
            cur = outer in cls
            if cur: types+=1
            continue
        if cur and re.match(r'^\s+(public|protected)', l): members+=1
    return types, members
print(len(deleted), len(ported))
print('deleted', count(names(deleted)))
print('deleted+ported', count(names(deleted)|names(ported)))
