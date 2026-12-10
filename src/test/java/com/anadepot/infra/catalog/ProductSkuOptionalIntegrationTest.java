package com.anadepot.infra.catalog;

import static com.anadepot.infra.DatabaseAssertions.assertRejected;
import static com.anadepot.testsupport.TestData.htg;
import static com.anadepot.testsupport.TestData.price;
import static com.anadepot.testsupport.TestData.product;
import static com.anadepot.testsupport.TestData.unique;
import static com.anadepot.testsupport.TestData.variant;
import static org.assertj.core.api.Assertions.assertThat;

import com.anadepot.core.catalog.model.ProductStatus;
import com.anadepot.infra.AbstractIntegrationTest;
import com.anadepot.testsupport.TestData;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner decision 2026-12-09: the SKU is optional everywhere. A product and its variants can be published without one; a blank value is stored
 * as NULL, so any number of products may have no reference while a given reference stays unique (V30).
 */
class ProductSkuOptionalIntegrationTest extends AbstractIntegrationTest {

	@Autowired PlatformTransactionManager tm;
	@Autowired ProductJpaRepository products;

	private TestData.CategoryFixture fx;

	@BeforeEach
	void category() {
		fx = TestData.category();
		catalog.saveCategory(fx.category());
	}

	private com.anadepot.core.catalog.model.Product saved(String sku, ProductStatus status) {
		return catalog.saveProduct(product(fx.category().id(), sku, status, List.of(), price(htg("1000.00"), null, 1)), staff);
	}

	@Test
	void severalProductsCanBePublishedWithoutASku() {
		var first = saved(null, ProductStatus.ACTIVE);
		var second = saved("   ", ProductStatus.ACTIVE);
		assertThat(products.findById(first.id()).orElseThrow().sku).isNull();
		assertThat(products.findById(second.id()).orElseThrow().sku).isNull();
	}

	@Test
	void severalVariantsCanBePublishedWithoutASku() {
		var saved = catalog.saveProduct(product(fx.category().id(), null, ProductStatus.ACTIVE,
				List.of(variant(null, Map.of(), Map.of()), variant("", Map.of(), Map.of())), price(htg("1000.00"), null, 1)), staff);
		assertThat(catalog.getProduct(saved.id()).variants()).hasSize(2).allSatisfy(v -> assertThat(v.sku()).isNull());
	}

	@Test
	void theDatabaseStillRefusesABlankSku() {
		var id = saved(unique("SKU"), ProductStatus.ACTIVE).id();
		assertRejected(tm, "products_sku_not_blank", () -> {
			var p = products.findById(id).orElseThrow();
			p.sku = "   ";
			products.saveAndFlush(p);
		});
	}

	@Test
	void aSkuCanBeRemovedFromAPublishedProduct() {
		var id = saved(unique("SKU"), ProductStatus.ACTIVE).id();
		new TransactionTemplate(tm).executeWithoutResult(s -> {
			var p = products.findById(id).orElseThrow();
			p.sku = null;
			products.saveAndFlush(p);
		});
		assertThat(products.findById(id).orElseThrow().sku).isNull();
	}
}
