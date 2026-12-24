import org.spockframework.runtime.model.parallel.ExecutionMode

// The scenarios of `internetTest` mostly wait, so they do that at the same time. The others have several
// processes of Java instead, as some of them look at what runs in their own. Those that mostly wait, and do not look at
// that, say so with `@Execution(CONCURRENT)`.
runner {
    parallel {
        enabled true
        if (!Boolean.getBoolean('hobnob.internet')) {
            defaultSpecificationExecutionMode ExecutionMode.SAME_THREAD
            defaultExecutionMode ExecutionMode.SAME_THREAD
        }
    }
}
