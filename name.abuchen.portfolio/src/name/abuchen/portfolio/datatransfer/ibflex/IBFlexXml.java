package name.abuchen.portfolio.datatransfer.ibflex;

import java.io.ByteArrayInputStream;
import java.io.IOException;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

@SuppressWarnings("nls")
final class IBFlexXml
{
    private IBFlexXml()
    {
    }

    static Element root(byte[] input) throws ParserConfigurationException, SAXException, IOException
    {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        // The rolling Flex cash report adds month- and year-to-date fields (240 attributes per currency).
        factory.setAttribute("jdk.xml.elementAttributeLimit", "256");
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        return builder.parse(new ByteArrayInputStream(input)).getDocumentElement();
    }
}
