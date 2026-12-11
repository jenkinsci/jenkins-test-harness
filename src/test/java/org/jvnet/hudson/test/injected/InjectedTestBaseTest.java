package org.jvnet.hudson.test.injected;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import java.util.stream.Stream;
import org.dom4j.Document;
import org.dom4j.io.SAXReader;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class InjectedTestBaseTest {

    static Stream<Arguments> jellyPiCases() {
        return Stream.of(
                Arguments.of("<?jelly escape-by-default='true'?><j:jelly xmlns:j='jelly:core'/>", true),
                Arguments.of("<?jelly escape-by-default=\"true\"?><j:jelly xmlns:j='jelly:core'/>", true),
                Arguments.of("<?jelly escape-by-default='false'?><j:jelly xmlns:j='jelly:core'/>", true),
                Arguments.of("<?jelly escape-by-default=\"false\"?><j:jelly xmlns:j='jelly:core'/>", true),
                Arguments.of("<?jelly trim=\"false\" escape-by-default='true'?><j:jelly xmlns:j='jelly:core'/>", true),
                Arguments.of(
                        "<?jelly trim='false'?><?jelly escape-by-default='true'?><j:jelly xmlns:j='jelly:core'/>",
                        true),
                Arguments.of("<?jelly escape-by-default=true?><j:jelly xmlns:j='jelly:core'/>", false),
                Arguments.of("<?jelly escape-by-default=false?><j:jelly xmlns:j='jelly:core'/>", false),
                Arguments.of("<?jelly escape-by-default = 'true'?><j:jelly xmlns:j='jelly:core'/>", false),
                Arguments.of("<?jelly escape-by-default='yes'?><j:jelly xmlns:j='jelly:core'/>", false),
                Arguments.of("<?other escape-by-default='true'?><j:jelly xmlns:j='jelly:core'/>", false),
                Arguments.of("<j:jelly xmlns:j='jelly:core'/>", false));
    }

    @ParameterizedTest
    @MethodSource("jellyPiCases")
    void detectsValidEscapeByDefaultProcessingInstruction(String xml, boolean expectedValid) throws Exception {
        Document dom = new SAXReader().read(new StringReader(xml));
        assertEquals(expectedValid, InjectedTestBase.hasValidEscapeByDefaultPi(dom), xml);
    }
}
