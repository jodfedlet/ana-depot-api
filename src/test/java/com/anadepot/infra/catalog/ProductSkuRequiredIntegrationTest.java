package com.anadepot.infra.catalog;

import static com.anadepot.infra.DatabaseAssertions.assertRejected;
import static com.anadepot.testsupport.TestData.htg;
import static com.anadepot.testsupport.TestData.price;
import static com.anadepot.testsupport.TestData.product;
import static com.anadepot.testsupport.TestData.unique;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.anadepot.core.catalog.model.ProductStatus;
import com.anadepot.core.shared.DomainRuleViolation;
import com.anadepot.infra.AbstractIntegrationTest;
import com.anadepot.testsupport.TestData;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Owner decision 2026-12-08: the product SKU stays mandatory; only a DRAFT may lack one. Domain rule ({@code sku_required}) and database constraint
 * ({@code products_sku_required_unless_draft}, V29) agree. Complements the protected {@code CatalogConstraintsIntegrationTest.anActiveProductMustHaveASku}.
 */
class ProductSkuRequiredIntegrationTest extends AbstractIntegrationTest {

	@Autowired PlatformTransactionManager tm;
	@Autowired ProductJpaRepository products;

	private TestData.CategoryFixture fx;

	@BeforeEach
	void category() {
		fx = TestData.category();
		catalog.saveCategory(fx.category());
	}

	private com.anadepot.core.catalog.model.Product saved(ProductStatus status) {
		return catalog.saveProduct(product(fx.category().id(), unique("SKU"), status, List.of(), price(htg("1000.00"), null, 1)), staff);
	}

	@Test
	void theDomainRefusesToPublishWithoutASku() {
		assertThatThrownBy(() -> catalog.saveProduct(product(fx.category().id(), null, ProductStatus.ACTIVE, List.of(), price(htg("1000.00"), null, 1)), staff))
				.isInstanceOf(DomainRuleViolation.class).hasFieldOrPropertyWithValue("code", "sku_required");
	}

	@Test
	void aDraftMayBeSavedWithoutASku() {
		var draft = catalog.saveProduct(product(fx.category().id(), null, ProductStatus.DRAFT, List.of(), price(htg("1000.00"), null, 1)), staff);
		assertThat(products.findById(draft.id()).orElseThrow().sku).isNull();
	}

	@Test
	void theDatabaseRefusesABlankSkuOnAPublishedProduct() {
		var id = saved(ProductStatus.ACTIVE).id();
		assertRejected(tm, "products_sku_required_unless_draft", () -> {
			var p = products.findById(id).orElseThrow();
			p.sku = "   ";
			products.saveAndFlush(p);
		});
	}

	@Test
	void theDatabaseRefusesAnInactiveProductWithoutASku() {
		var id = saved(ProductStatus.ACTIVE).id();
		assertRejected(tm, "products_sku_required_unless_draft", () -> {
			var p = products.findById(id).orElseThrow();
			p.status = ProductStatus.INACTIVE;
			p.sku = null;
			products.saveAndFlush(p);
		});
	}

	@Test
	void theDatabaseAcceptsADraftWithoutASku() {
		var id = saved(ProductStatus.DRAFT).id();
		new TransactionTemplate(tm).executeWithoutResult(s -> {
			var p = products.findById(id).orElseThrow();
			p.sku = null;
			products.saveAndFlush(p);
		});
		assertThat(products.findById(id).orElseThrow().sku).isNull();
	}
}
