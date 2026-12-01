package com.opsclear.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

/**
 * An org owner to email (ADR-0067 trial emails): the address and the language preference.
 */
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class OrgOwnerContactModel {

    private UUID userId;
    private String email;
    // users.preferences -> ui -> locale (ADR-0061), resolved in the query, not a DB column. Null when never set.
    private String locale;
}
