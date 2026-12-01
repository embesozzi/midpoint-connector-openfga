package com.twogenidentity.connectors.openfga.search;

import org.identityconnectors.framework.common.objects.Attribute;
import org.identityconnectors.framework.common.objects.Name;
import org.identityconnectors.framework.common.objects.Uid;
import org.identityconnectors.framework.common.objects.filter.AbstractFilterTranslator;
import org.identityconnectors.framework.common.objects.filter.EqualsFilter;

import java.util.List;

/**
 * Turns {@code __UID__ = x} or {@code __NAME__ = x} into the id x; both are the OpenFGA id. Any other filter becomes
 * a full search, and the ConnId framework filters its results.
 */
public class OpenFgaFilterTranslator extends AbstractFilterTranslator<String> {

    @Override
    protected String createEqualsExpression(EqualsFilter filter, boolean not) {
        if (not) {
            return null;
        }
        Attribute attribute = filter.getAttribute();
        if (!attribute.is(Uid.NAME) && !attribute.is(Name.NAME)) {
            return null;
        }
        List<Object> values = attribute.getValue();
        if (values == null || values.size() != 1 || values.get(0) == null) {
            return null;
        }
        return values.get(0).toString();
    }
}
