// The scenarios of `internetTest` mostly wait, so they do that at the same time. The others have several
// processes of Java instead, as some of them look at what runs in their own.
runner {
    parallel {
        enabled Boolean.getBoolean('hobnob.internet')
    }
}
