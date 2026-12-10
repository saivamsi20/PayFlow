package com.payflow.common.json;

import org.hibernate.type.SqlTypes;
import org.hibernate.type.descriptor.ValueBinder;
import org.hibernate.type.descriptor.ValueExtractor;
import org.hibernate.type.descriptor.WrapperOptions;
import org.hibernate.type.descriptor.java.JavaType;
import org.hibernate.type.descriptor.jdbc.BasicBinder;
import org.hibernate.type.descriptor.jdbc.BasicExtractor;
import org.hibernate.type.descriptor.jdbc.JdbcType;

import java.sql.CallableStatement;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;

/**
 * Binds JSON text to PostgreSQL jsonb columns. The default varchar binding
 * is rejected by the server ("column is of type jsonb but expression is of
 * type character varying"); sending the text as Types.OTHER lets PostgreSQL
 * cast it to the column type, without needing stringtype=unspecified on the
 * JDBC URL. Reading returns the column's JSON text for the String field.
 *
 * Used with {@code @JdbcType(PostgresJsonbJdbcType.class)} on the three
 * jsonb-backed String attributes (split_snapshot, outbox payload, event_types).
 */
public class PostgresJsonbJdbcType implements JdbcType {

    @Override
    public int getJdbcTypeCode() {
        return SqlTypes.JSON;
    }

    @Override
    public <X> ValueBinder<X> getBinder(JavaType<X> javaType) {
        return new BasicBinder<>(javaType, this) {
            @Override
            protected void doBind(PreparedStatement st, X value, int index, WrapperOptions options)
                    throws SQLException {
                String json = javaType.unwrap(value, String.class, options);
                if (json == null) {
                    st.setNull(index, Types.OTHER);
                } else {
                    st.setObject(index, json, Types.OTHER);
                }
            }

            @Override
            protected void doBind(CallableStatement st, X value, String name, WrapperOptions options)
                    throws SQLException {
                String json = javaType.unwrap(value, String.class, options);
                if (json == null) {
                    st.setNull(name, Types.OTHER);
                } else {
                    st.setObject(name, json, Types.OTHER);
                }
            }
        };
    }

    @Override
    public <X> ValueExtractor<X> getExtractor(JavaType<X> javaType) {
        return new BasicExtractor<>(javaType, this) {
            @Override
            protected X doExtract(ResultSet rs, int paramIndex, WrapperOptions options)
                    throws SQLException {
                return javaType.wrap(rs.getString(paramIndex), options);
            }

            @Override
            protected X doExtract(CallableStatement st, int index, WrapperOptions options)
                    throws SQLException {
                return javaType.wrap(st.getString(index), options);
            }

            @Override
            protected X doExtract(CallableStatement st, String name, WrapperOptions options)
                    throws SQLException {
                return javaType.wrap(st.getString(name), options);
            }
        };
    }
}
