package com.mparticle.identity;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.Map;

public class MParticleUserNullAttributesTest {
    private static final long MP_ID = 1L;
    private MParticleUserDelegate delegate;
    private MParticleUser user;

    @Before
    public void setup() {
        delegate = mock(MParticleUserDelegate.class);
        user = MParticleUserImpl.getInstance(null, MP_ID, delegate);
    }

    @Test
    public void nullAttributeMapReturnsFalseWithoutDelegating() {
        assertFalse(user.setUserAttributes(null));
        verifyNoInteractions(delegate);
    }

    @Test
    public void nullAttributeValueIsForwarded() {
        when(delegate.setUserAttribute("tag", null, MP_ID)).thenReturn(true);

        assertTrue(user.setUserAttribute("tag", null));
        verify(delegate).setUserAttribute("tag", null, MP_ID);
    }

    @Test
    public void nullMapValueIsForwarded() {
        when(delegate.setUserAttribute("tag", null, MP_ID)).thenReturn(true);
        Map<String, Object> attributes = Collections.singletonMap("tag", null);

        assertTrue(user.setUserAttributes(attributes));
        verify(delegate).setUserAttribute("tag", null, MP_ID);
    }

    @Test
    public void nullAttributeKeyIsForwarded() {
        assertFalse(user.setUserAttribute(null, "value"));
        verify(delegate).setUserAttribute(null, "value", MP_ID);
    }

    @Test
    public void nullMapKeyIsForwarded() {
        assertFalse(user.setUserAttributes(Collections.singletonMap(null, "value")));
        verify(delegate).setUserAttribute(null, "value", MP_ID);
    }

    @Test
    public void nullAttributeListIsForwarded() {
        assertFalse(user.setUserAttributeList("list", null));
        verify(delegate).setUserAttributeList("list", null, MP_ID);
    }

    @Test
    public void nullAttributeListKeyIsForwarded() {
        assertFalse(user.setUserAttributeList(null, Collections.singletonList("value")));
        verify(delegate).setUserAttributeList(null, Collections.singletonList("value"), MP_ID);
    }

    @Test
    public void nullIncrementKeyIsForwarded() {
        assertFalse(user.incrementUserAttribute(null, 1));
        verify(delegate).incrementUserAttribute(null, 1, MP_ID);
    }

    @Test
    public void nullRemovalKeyIsForwarded() {
        assertFalse(user.removeUserAttribute(null));
        verify(delegate).removeUserAttribute(null, MP_ID);
    }

    @Test
    public void nullTagIsForwarded() {
        assertFalse(user.setUserTag(null));
        verify(delegate).setUserAttribute(null, null, MP_ID);
    }

    @Test
    public void tagUsesNullAttributeValue() {
        when(delegate.setUserAttribute("tag", null, MP_ID)).thenReturn(true);

        assertTrue(user.setUserTag("tag"));
        verify(delegate).setUserAttribute("tag", null, MP_ID);
    }
}
