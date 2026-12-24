package hobnob

import com.tngtech.archunit.core.domain.JavaClass
import com.tngtech.archunit.core.domain.JavaClasses
import com.tngtech.archunit.core.domain.JavaModifier
import com.tngtech.archunit.core.importer.ClassFileImporter
import dev.hobnob.api.Hobnob
import dev.hobnob.core.HobnobCore
import org.jspecify.annotations.NullMarked
import spock.lang.Narrative
import spock.lang.Shared
import spock.lang.Specification
import spock.lang.Subject
import spock.lang.Title

@Title('The shape of the code')
@Narrative('''
Many apps are to be built on Hobnob, and it should be possible to replace everything behind its API without
changing one of them. This works as long as the API keeps some promises about its structure. A compiler
does not check these promises, and a reviewer easily misses when one is broken, so they are checked here.
''')
@Subject([Hobnob, HobnobCore])
class The_Shape_Of_The_Code_Spec extends Specification {

    @Shared JavaClasses api = new ClassFileImporter().importPackages('dev.hobnob.api')
    @Shared JavaClasses core = new ClassFileImporter().importPackages('dev.hobnob.core')

    private static JavaClass withoutArray(JavaClass type) { type.array ? type.baseComponentType : type }

    def 'The API uses nothing but the JDK, Sprouts, the JSpecify annotations and itself'() {
        reportInfo """
            If a type of the API used a class of the library that makes the fast way, every app would depend on that library too, and
            replacing it would break all of them.
        """
        when: 'every type that a class in `dev.hobnob.api` uses is collected, except for those that are allowed'
            var allowed = ['java.lang.', 'java.util.', 'java.time.', 'java.net.', 'java.nio.', 'java.security.', 'sprouts.', 'org.jspecify.', 'dev.hobnob.api.']
            var others = api.collectMany { type ->
                type.directDependenciesFromSelf
                    .collect { withoutArray(it.targetClass) }
                    .findAll { used -> !used.primitive && !allowed.any { used.name.startsWith(it) } }
                    .collect { "${type.name} uses ${it.name}".toString() }
            }

        then: 'there is none'
            !api.empty
            others == []
    }

    def 'No name in the API says which technology is behind it'() {
        reportInfo """
            The two ways are called fast and slow, and not by the technologies that make them today. Another one can take
            the place of either, and the names stay right.
        """
        when: 'the names of all types, methods and fields in the API are collected'
            var names = api.collectMany { type -> [type.name] + type.methods*.name + type.fields*.name }

        then: 'none of them has the name of a technology in it'
            names.findAll { it =~ /(?i)iroh|onion|quic|socks|relay|(^|[a-z.])Tor($|[A-Z])|\btor\b/ } == []
    }

    def 'Every type of the API says in its name that it belongs to Hobnob'() {
        reportInfo """
            Words such as "command", "connection" and "settings" are in many programs, often several times. A reader who comes across a `HobnobCommand`
            in an app knows what it is without a look at the imports, and it never collides with a `Command` of the app's own. A type inside another
            one, such as `HobnobCommand.Connect`, has the name of the outer one in front of it already.
        """
        when: 'the types of the API that are not inside another one, and whose names do not begin with "Hobnob", are collected'
            var others = api.findAll { it.topLevelClass && it.simpleName != 'package-info' && !it.simpleName.startsWith('Hobnob') }

        then: 'there are none'
            others*.simpleName == []
    }

    def 'The API has one place that changes, the interface `Hobnob`, and values for everything else'() {
        reportInfo """
            A value can be kept, compared, sent to another thread and turned into something else, and never surprises anybody.
            So all that an app gives to Hobnob and gets from it is a value: a record, an enum, or an interface that only
            has those. `HobnobPeerSecret` is a class, as it hides its secret, but behaves the same.
        """
        when: 'the types of the API that are neither a record nor an enum are collected'
            var others = api.findAll { !it.record && !it.enum && it.modifiers.contains(JavaModifier.PUBLIC) && it.simpleName != 'package-info' }

        and: 'those of them that are not sealed, which would mean that there can only be values behind them'
            var open = others.findAll { !Class.forName(it.name).sealed }*.simpleName.toSet()

        then: 'they are `Hobnob` with what its `watch` gives, and `HobnobPeerSecret`'
            open == ['Hobnob', 'Subscription', 'HobnobPeerSecret'] as Set
    }

    def 'No record of the API holds a collection or an array that can be changed'() {
        reportInfo """
            A record with a `java.util.List` can be changed through that list, by whoever still
            holds it. The collections of Sprouts cannot be changed: adding to one makes another one.
        """
        when: 'the fields of the records that hold a collection that can be changed are collected'
            var changeable = api.findAll { it.record }.collectMany { type ->
                type.fields.findAll { field -> field.rawType.array || field.rawType.isAssignableTo(Collection) || field.rawType.isAssignableTo(Map) }
                    .collect { "${type.simpleName}.${it.name}".toString() }
            }

        then: 'there are none'
            changeable == []
    }

    def 'Behind the API there is one public class, `HobnobCore`, whose only own method is `open`'() {
        reportInfo """
            An app needs one thing from the implementation: a `Hobnob`. Whatever else was public there, some app would use one day, and
            then it could not be changed any more.
        """
        when: 'the public classes of `dev.hobnob.core` are collected'
            var visible = core.findAll { it.modifiers.contains(JavaModifier.PUBLIC) && it.topLevelClass && it.simpleName != 'package-info' }

        then: 'there is one'
            visible*.simpleName == ['HobnobCore']

        and: 'its public methods are those of `Hobnob`, and `open`'
            visible.first().methods.findAll { it.modifiers.contains(JavaModifier.PUBLIC) && !it.modifiers.contains(JavaModifier.SYNTHETIC) }*.name.toSet() ==
                    ['open', 'state', 'tell', 'watch', 'close'] as Set
    }

    def 'Both packages are `@NullMarked`, so nothing in them can be null unless it says so'() {
        reportInfo """
            `@NullMarked` on a package means that a type in it without `@Nullable` is never null.
            The build checks this with NullAway, but only in packages that have the annotation:
            without it, the checks would silently stop. Kotlin reads the annotation too, and then
            treats `String` as `String` and not as `String?`.
        """
        expect: 'the annotation is on the package'
            Class.forName(name + '.package-info').isAnnotationPresent(NullMarked)

        where:
            name << ['dev.hobnob.api', 'dev.hobnob.core']
    }
}
