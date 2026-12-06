package edu.zsc.ai.domain.mapper.db;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import edu.zsc.ai.domain.model.entity.db.SqlSnippet;
import org.apache.ibatis.annotations.Mapper;

/**
 * SQL Snippet Mapper.
 *
 * @author Data-Agent
 */
@Mapper
public interface SqlSnippetMapper extends BaseMapper<SqlSnippet> {
}
